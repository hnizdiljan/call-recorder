package cz.hnizdil.callrecorder.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.SpeakerMethod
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
class SummaryDaoTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
        .allowMainThreadQueries().build()
    private val calls = db.callDao()
    private val transcripts = db.transcriptDao()
    private val dao = db.summaryDao()

    @After fun close() = db.close()

    private suspend fun insertCall(name: String? = "Jan", startedAt: Long = 1): Long {
        val id = calls.insert(
            CallEntity(
                startedAt = startedAt, contactName = name, status = CallStatus.RECORDED,
                audioSource = AudioSourceOption.VOICE_RECOGNITION, speakerMethod = SpeakerMethod.OFF,
            ),
        )
        transcripts.replace(id, listOf(phrase(id, 0, "dépéhá"), phrase(id, 900, "druhá")))
        return id
    }

    private fun phrase(callId: Long, startMs: Long, text: String) =
        PhraseEntity(callId = callId, speaker = 0, isMe = true, startMs = startMs, durationMs = 500, text = text)

    private fun summary(id: Long, title: String = "Nabídka") = SummaryEntity(id, title, "Shrnutí.", listOf("12 000 Kč", "úterý"))
    private fun task(id: Long, text: String, owner: TaskOwner = TaskOwner.ME, due: String? = null) =
        TaskEntity(callId = id, text = text, owner = owner, due = due)
    private suspend fun source(id: Long) = transcripts.getPhrases(id)

    @Test
    fun transcriptQueuesSummaryAtomically() = runTest {
        val id = insertCall()
        assertEquals(StepStatus.QUEUED, calls.getById(id)!!.summaryStatus)
        assertEquals(listOf(id), dao.findCallIds(StepStatus.QUEUED))
        transcripts.replace(id, emptyList())
        assertEquals(StepStatus.NONE, calls.getById(id)!!.summaryStatus)
    }

    /** Před přepnutím na placenou službu se počítají i hovory, které na přepis teprve čekají. */
    @Test
    fun waitingCountsCallsStillBeingTranscribed() = runTest {
        val queued = insertCall()
        assertEquals(1, dao.countWaiting())
        val transcribing = insertCall()
        calls.update(calls.getById(transcribing)!!.copy(transcriptStatus = StepStatus.QUEUED, summaryStatus = StepStatus.NONE))
        assertEquals(2, dao.countWaiting())
        calls.update(calls.getById(queued)!!.copy(localOnly = true))
        assertEquals(1, dao.countWaiting())
    }

    @Test
    fun replaceSavesEverything() = runTest {
        val id = insertCall()
        val source = source(id)
        val corrections = listOf(PhraseCorrection(source[0].id, "DPH", false), PhraseCorrection(source[1].id, null, true))
        assertTrue(dao.replace(id, source, summary(id), listOf(task(id, "Poslat fotku", due = "2026-12-18")), corrections))
        assertEquals(summary(id), dao.observeSummary(id).first())
        assertEquals("2026-12-18", dao.observeTasks(id).first().single().due)
        assertEquals(listOf("DPH", "druhá"), transcripts.getPhrases(id).map { it.shownText })
        assertEquals(listOf(false, true), transcripts.getPhrases(id).map { it.uncertain })
        assertEquals("dépéhá", transcripts.getPhrases(id)[0].text)
        assertEquals(StepStatus.DONE, calls.getById(id)!!.summaryStatus)
        assertEquals(listOf(CallTitle(id, "Nabídka")), dao.observeTitles().first())
    }

    @Test
    fun secondSummaryReplacesFirst() = runTest {
        val id = insertCall()
        val source = source(id)
        dao.replace(id, source, summary(id), listOf(task(id, "A"), task(id, "B")), listOf(PhraseCorrection(source[0].id, "DPH", false)))
        dao.replace(id, source, summary(id, "Jinak"), listOf(task(id, "C")), emptyList())
        assertEquals("Jinak", dao.observeSummary(id).first()!!.title)
        assertEquals(listOf("C"), dao.observeTasks(id).first().map { it.text })
        assertNull(transcripts.getPhrases(id)[0].correctedText)
    }

    /** Model v telefonu přepis neopravuje, dřívější opravy od Azure platí dál. */
    @Test
    fun summaryWithoutCorrectionsKeepsTheEarlierOnes() = runTest {
        val id = insertCall()
        val source = source(id)
        dao.replace(id, source, summary(id), emptyList(), listOf(PhraseCorrection(source[0].id, "DPH", false)))
        dao.replace(id, source, summary(id, "Jinak"), emptyList(), null)
        assertEquals("DPH", transcripts.getPhrases(id)[0].correctedText)
    }

    @Test
    fun doneTaskStaysDoneAfterRepeatedSummary() = runTest {
        val id = insertCall()
        dao.replace(id, source(id), summary(id), listOf(task(id, "Poslat fotku"), task(id, "Zavolat")), emptyList())
        dao.setTaskDone(dao.observeTasks(id).first()[0].id, true)
        dao.replace(id, source(id), summary(id), listOf(task(id, "poslat fotku. "), task(id, "Zavolat")), emptyList())
        assertEquals(listOf(true, false), dao.observeTasks(id).first().map { it.done })
    }

    /** Mezitím vznikl nový přepis nebo hovor zmizel – staré shrnutí k němu nepatří. */
    @Test
    fun staleSummaryIsNotSaved() = runTest {
        val id = insertCall()
        val old = source(id)
        transcripts.replace(id, listOf(phrase(id, 0, "nový přepis")))
        assertFalse(dao.replace(id, old, summary(id), listOf(task(id, "A")), emptyList()))
        assertNull(dao.observeSummary(id).first())
        assertEquals(StepStatus.QUEUED, calls.getById(id)!!.summaryStatus)
        calls.delete(calls.getById(id)!!)
        assertFalse(dao.replace(id, emptyList(), summary(id), listOf(task(id, "A")), emptyList()))
    }

    @Test
    fun openTasksComeFromAllCallsByDueDate() = runTest {
        val a = insertCall("Jan", 1); val b = insertCall(null, 2)
        dao.replace(a, source(a), summary(a), listOf(task(a, "bez termínu"), task(a, "později", due = "2027-01-13")), emptyList())
        dao.replace(b, source(b), summary(b), listOf(task(b, "brzy", TaskOwner.OTHER, "2026-12-18"), task(b, "hotovo")), emptyList())
        dao.setTaskDone(dao.observeTasks(b).first()[1].id, true)
        val open = dao.observeOpenTasks().first()
        assertEquals(listOf("brzy", "později", "bez termínu"), open.map { it.task.text })
        assertEquals(listOf(null, "Jan", "Jan"), open.map { it.contactName })
        assertEquals(listOf("Nabídka"), open.map { it.callTitle }.distinct())
    }

    /** Jestli ukázat záložku Úkoly: stačí vědět, že nějaký otevřený je, bez načítání všech. */
    @Test
    fun hasOpenTasksFollowsDoneState() = runTest {
        assertFalse(dao.observeHasOpenTasks().first())
        val id = insertCall()
        dao.replace(id, source(id), summary(id), listOf(task(id, "A")), emptyList())
        assertTrue(dao.observeHasOpenTasks().first())
        dao.setTaskDone(dao.observeTasks(id).first().single().id, true)
        assertFalse(dao.observeHasOpenTasks().first())
    }

    @Test
    fun deletingCallDeletesSummaryAndTasks() = runTest {
        val id = insertCall()
        dao.replace(id, source(id), summary(id), listOf(task(id, "A")), emptyList())
        calls.delete(calls.getById(id)!!)
        assertTrue(dao.observeOpenTasks().first().isEmpty())
        assertTrue(dao.observeTitles().first().isEmpty())
    }

    /** Stejně znějící úkol druhé strany není ten můj odškrtnutý. */
    @Test
    fun doneStateBelongsToOwner() = runTest {
        val id = insertCall()
        val tasks = listOf(task(id, "Zavolat zpět", TaskOwner.OTHER), task(id, "Zavolat zpět"))
        dao.replace(id, source(id), summary(id), tasks, emptyList())
        dao.setTaskDone(dao.observeTasks(id).first()[1].id, true)
        dao.replace(id, source(id), summary(id), tasks, emptyList())
        assertEquals(listOf(false, true), dao.observeTasks(id).first().map { it.done })
    }

    /** Splněný úkol, který model napodruhé nevrátil, se neztratí. */
    @Test
    fun unmatchedDoneTaskIsKept() = runTest {
        val id = insertCall()
        dao.replace(id, source(id), summary(id), listOf(task(id, "Poslat nabídku"), task(id, "Zavolat")), emptyList())
        dao.setTaskDone(dao.observeTasks(id).first()[0].id, true)
        dao.replace(id, source(id), summary(id), listOf(task(id, "Zavolat")), emptyList())
        assertEquals(listOf("Zavolat" to false, "Poslat nabídku" to true), dao.observeTasks(id).first().map { it.text to it.done })
    }

    /** Úkoly změní vlastníka hned, i kdyby se nové shrnutí nepovedlo. */
    @Test
    fun swapFlipsTasksAndQueuesSummaryAtOnce() = runTest {
        val id = insertCall()
        val before = source(id)
        val tasks = listOf(task(id, "a"), task(id, "b", TaskOwner.OTHER), task(id, "c", TaskOwner.UNKNOWN))
        dao.replace(id, before, summary(id), tasks, emptyList())
        transcripts.swapSpeakers(id, summarize = true)
        assertEquals(listOf(TaskOwner.OTHER, TaskOwner.ME, TaskOwner.UNKNOWN), dao.observeTasks(id).first().map { it.owner })
        assertEquals(StepStatus.QUEUED, calls.getById(id)!!.summaryStatus)
        assertFalse(transcripts.getPhrases(id)[0].isMe)
        // Shrnutí rozpracované před prohozením má vlastníky obráceně.
        assertFalse(dao.replace(id, before, summary(id), tasks, emptyList()))
    }

    @Test
    fun countsOpenTasksPerCall() = runTest {
        val id = insertCall()
        val other = insertCall()
        dao.replace(id, source(id), summary(id), listOf(task(id, "a"), task(id, "b"), task(id, "c")), emptyList())
        dao.replace(other, source(other), summary(other), listOf(task(other, "d")), emptyList())
        dao.setTaskDone(dao.observeTasks(id).first()[0].id, true)
        dao.setTaskDone(dao.observeTasks(other).first()[0].id, true)
        assertEquals(listOf(OpenTaskCount(id, 2)), dao.observeOpenTaskCounts().first())
        assertEquals(setOf("a", "d"), dao.observeDoneTasks().first().map { it.task.text }.toSet())
    }

    /** Stejná pravidla jako findMissing() přepisů a shrnutí, ať tlačítko slibuje to, co udělá. */
    @Test
    fun missingCountMatchesWhatWouldBeQueued() = runTest {
        suspend fun recorded(audio: String?, silent: Boolean = false) = calls.insert(
            CallEntity(
                startedAt = 1, audioPath = audio, silentWarning = silent, status = CallStatus.RECORDED,
                audioSource = AudioSourceOption.VOICE_RECOGNITION, speakerMethod = SpeakerMethod.OFF,
            ),
        )
        recorded("/a.m4a"); recorded("/b.m4a", silent = true); recorded(null)
        val transcribed = insertCall()
        dao.setStatus(transcribed, StepStatus.FAILED, "x")
        insertCall() // shrnutí už čeká
        assertEquals(transcripts.findMissing().size + dao.findMissing().size, dao.observeMissingCount().first())
        assertEquals(2, dao.observeMissingCount().first())
        assertEquals("bez Azure nemá kdo shrnovat", transcripts.findMissing().size, dao.observeMissingCount(summarizes = false).first())
    }

    /** Přepis v telefonu smí i k hovorům, které telefon nesmí opustit; shrnutí z Azure ne. */
    @Test
    fun privateCallsAreMissingOnlyForPhoneTranscription() = runTest {
        val private = calls.insert(
            CallEntity(
                startedAt = 1, audioPath = "/a.m4a", status = CallStatus.RECORDED, localOnly = true,
                audioSource = AudioSourceOption.VOICE_RECOGNITION, speakerMethod = SpeakerMethod.OFF,
            ),
        )
        assertEquals(emptyList<Long>(), transcripts.findMissing())
        assertEquals(listOf(private), transcripts.findMissing(inPhone = true))
        assertEquals(0, dao.observeMissingCount().first())
        assertEquals(1, dao.observeMissingCount(inPhone = true).first())
    }

    @Test
    fun hasOpenTasksAndOneShotOpenTasksStayInSync() = runTest {
        assertFalse(dao.observeHasOpenTasks().first())
        assertTrue(dao.openTasks().isEmpty())
        val a = insertCall("Jan", 1); val b = insertCall("Petr", 2)
        dao.replace(a, source(a), summary(a, "A"), listOf(task(a, "později", due = "2027-01-13")), emptyList())
        dao.replace(b, source(b), summary(b, "B"), listOf(task(b, "dříve", due = "2026-12-18")), emptyList())
        assertTrue(dao.observeHasOpenTasks().first())
        assertEquals(dao.observeOpenTasks().first(), dao.openTasks())
        for (item in dao.openTasks()) dao.setTaskDone(item.task.id, true)
        assertFalse(dao.observeHasOpenTasks().first())
        assertTrue(dao.openTasks().isEmpty())
    }

    @Test
    fun summaryFtsIndexesTitleSummaryAndKeyPoints() = runTest {
        val id = insertCall()
        dao.replace(id, source(id), SummaryEntity(id, "Servis klimatizace", "Domluva na úterý.", listOf("12 000 Kč", "Poslat fakturu")), emptyList(), emptyList())
        assertEquals(listOf(id), dao.searchCalls(ftsQuery("klima")!!))
        assertEquals(listOf(id), dao.searchCalls(ftsQuery("utery")!!))
        assertEquals(listOf(id), dao.searchCalls(ftsQuery("faktur")!!))
        dao.replace(id, source(id), SummaryEntity(id, "Nový název", "Jiný obsah.", emptyList()), emptyList(), emptyList())
        assertTrue(dao.searchCalls(ftsQuery("klima")!!).isEmpty())
        assertEquals(listOf(id), dao.searchCalls(ftsQuery("nazev")!!))
        calls.delete(calls.getById(id)!!)
        assertTrue(dao.searchCalls(ftsQuery("nazev")!!).isEmpty())
    }

    @Test
    fun clearCorrectionsSkipsUnmodifiedPhrases() = runTest {
        val id = insertCall()
        val raw = db.openHelper.writableDatabase
        fun lastChanges(): Int = raw.query("SELECT changes()").use { it.moveToFirst(); it.getInt(0) }
        dao.clearCorrections(id)
        assertEquals(0, lastChanges())
        val firstPhrase = source(id).first()
        dao.correct(firstPhrase.id, "Opraveno", false)
        dao.clearCorrections(id)
        assertEquals(1, lastChanges())
        assertNull(transcripts.getPhrases(id).first().correctedText)
    }

    @Test
    fun targetedCallQueriesReturnOnlyMatchingCalls() = runTest {
        val a = insertCall("Jan", 10); val b = insertCall("Jan", 20); val c = insertCall("Petr", 30)
        dao.replace(a, source(a), summary(a, "Starší"), listOf(task(a, "Úkol A")), emptyList())
        dao.replace(b, source(b), summary(b, "Novější"), emptyList(), emptyList())
        dao.replace(c, source(c), summary(c, "Cizí"), listOf(task(c, "Úkol C")), emptyList())
        assertEquals(setOf("Starší", "Novější"), dao.observeSummariesForCalls(listOf(a, b)).first().map { it.title }.toSet())
        assertEquals(listOf("Úkol A"), dao.observeOpenTasksForCalls(listOf(a, b)).first().map { it.task.text })
        assertEquals(LatestCallTitle(b, 20L, "Novější"), dao.findLatestTitleForCalls(listOf(a, b)))
        assertEquals(listOf("Úkol A"), dao.findOpenTasksForCalls(listOf(a, b), 3).map { it.task.text })
    }
}
