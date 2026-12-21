package cz.hnizdil.callrecorder.ui.detail

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cz.hnizdil.callrecorder.data.AppDatabase
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.CallStorage
import cz.hnizdil.callrecorder.data.PhraseEntity
import cz.hnizdil.callrecorder.data.StepStatus
import cz.hnizdil.callrecorder.data.SummaryEntity
import cz.hnizdil.callrecorder.data.TaskEntity
import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.recording.FakeCallDao
import cz.hnizdil.callrecorder.recording.FakeFinalizer
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CallDetailViewModelTest {
    @get:Rule val tmp = TemporaryFolder()
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
        .allowMainThreadQueries().build()
    private val transcripts = db.transcriptDao()
    private val requested = mutableListOf<Long>()
    private val summaryRequested = mutableListOf<Long>()
    private val cleared = mutableListOf<Long>()

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() { Dispatchers.resetMain(); db.close() }

    private fun viewModel(id: Long, finalizer: FakeFinalizer = FakeFinalizer(), dao: FakeCallDao = FakeCallDao()) = CallDetailViewModel(
        id, dao, CallStorage(tmp.root), finalizer, transcripts, db.summaryDao(),
        requestTranscript = { requested += it }, requestSummary = { summaryRequested += it },
        clearNotifications = { cleared += it },
    )

    private fun call(audio: String? = null, wav: String? = null) = CallEntity(
        id = 1, startedAt = 0, audioPath = audio, wavPath = wav,
        audioSource = AudioSourceOption.MIC, speakerMethod = SpeakerMethod.OFF, status = CallStatus.FAILED,
    )

    private fun phrase(startMs: Long, isMe: Boolean = true) =
        PhraseEntity(callId = 1, speaker = 0, isMe = isMe, startMs = startMs, durationMs = 500, text = "x")

    @Test
    fun retryEnqueuesFinalization() {
        val finalizer = FakeFinalizer()
        viewModel(7, finalizer).retry()
        assertEquals(listOf(7L), finalizer.enqueued)
    }

    @Test
    fun deletedCallIsMissingAndLeavesNoNotification() = runTest {
        val vm = viewModel(7)
        vm.delete {}
        assertEquals(listOf(7L), cleared)
        assertEquals(true, vm.missing.first { it })
    }

    @Test
    fun transcribeRequestsTranscript() {
        viewModel(7).transcribe()
        assertEquals(listOf(7L), requested)
    }

    @Test
    fun swapSpeakersChangesPhrases() = runTest {
        val id = db.callDao().insert(call())
        transcripts.replace(id, listOf(phrase(0, isMe = true)))
        viewModel(id).swapSpeakers().join()
        assertEquals(false, transcripts.observePhrases(id).first { !it.single().isMe }.single().isMe)
        // „Moje“ úkoly a úkoly druhé strany se tím také prohodily.
        assertEquals(listOf(id), summaryRequested)
    }

    @Test
    fun taskCanBeFinishedAndReturned() = runTest {
        val id = db.callDao().insert(call())
        transcripts.replace(id, listOf(phrase(0)))
        val summaries = db.summaryDao()
        val task = TaskEntity(callId = id, text = "Poslat fotku", owner = TaskOwner.ME, due = null)
        summaries.replace(id, transcripts.getPhrases(id), SummaryEntity(id, "T", "S", emptyList()), listOf(task), emptyList())
        val taskId = summaries.observeTasks(id).first().single().id
        viewModel(id).setTaskDone(taskId, true).join()
        assertEquals(true, summaries.observeTasks(id).first().single().done)
        viewModel(id).setTaskDone(taskId, false).join()
        assertEquals(false, summaries.observeTasks(id).first().single().done)
    }

    @Test
    fun playableFilePrefersM4aThenExistingWav() {
        val m4a = tmp.newFile("a.m4a"); val wav = tmp.newFile("a.wav")
        assertEquals(m4a, playableFile(call(audio = m4a.path, wav = wav.path)))
        assertEquals(wav, playableFile(call(wav = wav.path)))
        assertNull(playableFile(call(wav = File(tmp.root, "missing.wav").path)))
    }

    @Test
    fun activePhraseIsTheLastStartedOne() {
        val phrases = listOf(phrase(1_000), phrase(2_000), phrase(2_000), phrase(5_000))
        assertEquals(-1, activePhrase(phrases, 0))
        assertEquals(0, activePhrase(phrases, 1_000))
        assertEquals(2, activePhrase(phrases, 4_999))
        assertEquals(3, activePhrase(phrases, 60_000))
        assertEquals(-1, activePhrase(emptyList(), 100))
    }

    @Test
    fun progressSaysWhatToDoNext() {
        val done = call().copy(status = CallStatus.RECORDED)
        fun now(transcript: StepStatus, summary: StepStatus = StepStatus.NONE, text: Boolean = false, summarized: Boolean = false) =
            progress(done.copy(transcriptStatus = transcript, summaryStatus = summary), text, summarized)
        assertEquals(Action.TRANSCRIBE, now(StepStatus.NONE)!!.action)
        assertEquals(true, now(StepStatus.RUNNING)!!.working)
        assertEquals(Action.RETRY_TRANSCRIPT, now(StepStatus.FAILED)!!.action)
        assertEquals(Action.SUMMARIZE, now(StepStatus.DONE, text = true)!!.action)
        assertEquals(Action.RETRY_SUMMARY, now(StepStatus.DONE, StepStatus.FAILED, text = true)!!.action)
        assertEquals(Progress("V nahrávce nebyla rozpoznaná žádná řeč"), now(StepStatus.DONE))
        assertNull(now(StepStatus.DONE, StepStatus.DONE, text = true, summarized = true))
        assertNull("chybu nahrávky ukazuje hlavička", progress(call(), false, false))
    }

    @Test
    fun recordingOnlyModeOffersNoTranscript() {
        val done = call().copy(status = CallStatus.RECORDED)
        fun now(call: CallEntity) = progress(call, hasTranscript = false, hasSummary = false, transcribes = false)
        assertNull(now(done))
        assertNull(now(done.copy(transcriptStatus = StepStatus.FAILED)))
        assertEquals(Progress("Hovor zůstává jen v telefonu"), now(done.copy(localOnly = true)))
        assertEquals("nahrávka se připravuje i tak", true, now(done.copy(status = CallStatus.FINALIZING))!!.working)
    }

    @Test
    fun speedIsWrittenInCzech() = assertEquals(listOf("1×", "1,25×", "2×"), listOf(1f, 1.25f, 2f).map(::speedLabel))

    @Test
    fun privateCallInPhoneOffersPlainTranscription() {
        val private = call().copy(status = CallStatus.RECORDED, localOnly = true)
        assertEquals(Action.TRANSCRIBE_PRIVATE, progress(private, false, false)?.action)
        assertEquals(Action.TRANSCRIBE, progress(private, false, false, inPhone = true)?.action)
        assertEquals(Action.TRANSCRIBE_ONLY, progress(private, false, false, inPhone = true, summarizes = false)?.action)
    }

    @Test
    fun summaryIsNotOfferedWithoutAzure() {
        val transcribed = call().copy(status = CallStatus.RECORDED, transcriptStatus = StepStatus.DONE)
        assertEquals(Action.SUMMARIZE, progress(transcribed, true, false)?.action)
        assertNull(progress(transcribed, true, false, summarizes = false))
    }

    @Test
    fun filesResolvesPlayableOriginalAndSidesOffMain() = runTest {
        val m4a = tmp.newFile("call.m4a")
        val flac = tmp.newFile("call.flac")
        val me = tmp.newFile("call.me.m4a").apply { writeBytes(byteArrayOf(1)) }
        val other = tmp.newFile("call.other.m4a").apply { writeBytes(byteArrayOf(2)) }
        val dao = FakeCallDao()
        val id = dao.insert(call(audio = m4a.path).copy(originalPath = flac.path, status = CallStatus.RECORDED))
        val vm = viewModel(id, dao = dao)
        val resolved = vm.files.first { it.loaded }
        assertEquals(CallFiles(playable = m4a, original = flac, sides = listOf(me, other), loaded = true), resolved)
    }

    @Test
    fun deleteRemovesFilesAndCallAndNotifiesCaller() = runTest {
        val m4a = tmp.newFile("del.m4a")
        val lev = tmp.newFile("del.lev")
        val dao = FakeCallDao()
        val id = dao.insert(call(audio = m4a.path).copy(status = CallStatus.RECORDED))
        val vm = viewModel(id, dao = dao)
        val done = CompletableDeferred<Unit>()
        vm.delete { done.complete(Unit) }
        done.await()
        assertFalse(m4a.exists())
        assertFalse(lev.exists())
        assertNull(dao.getById(id))
        assertEquals(listOf(id), cleared)
        assertEquals(true, vm.missing.first { it })
    }
}
