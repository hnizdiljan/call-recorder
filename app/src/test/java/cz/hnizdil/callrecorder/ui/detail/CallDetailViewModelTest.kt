package cz.hnizdil.callrecorder.ui.detail

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cz.hnizdil.callrecorder.data.AppDatabase
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.CallStorage
import cz.hnizdil.callrecorder.data.ContactDetails
import cz.hnizdil.callrecorder.data.ContactSuggestion
import cz.hnizdil.callrecorder.data.PhraseEntity
import cz.hnizdil.callrecorder.data.RefusedContact
import cz.hnizdil.callrecorder.data.StepStatus
import cz.hnizdil.callrecorder.data.SummaryEntity
import cz.hnizdil.callrecorder.data.TaskEntity
import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.recording.FakeCallDao
import cz.hnizdil.callrecorder.recording.FakeFinalizer
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import cz.hnizdil.callrecorder.settings.SummaryService
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    private fun viewModel(id: Long, finalizer: FakeFinalizer = FakeFinalizer(), dao: FakeCallDao = FakeCallDao(), settings: AzureSettings = AzureSettings("https://a", "k", "m")) = CallDetailViewModel(
        id, dao, CallStorage(tmp.root), finalizer, transcripts, db.summaryDao(),
        requestTranscript = { id, _ -> requested += id }, requestSummary = { id, _ -> summaryRequested += id },
        clearNotifications = { cleared += it }, settings = kotlinx.coroutines.flow.flowOf(settings),
    )

    private fun call(audio: String? = null, wav: String? = null) = CallEntity(
        id = 1, startedAt = 0, audioPath = audio, wavPath = wav,
        audioSource = AudioSourceOption.MIC, speakerMethod = SpeakerMethod.OFF, status = CallStatus.FAILED,
    )

    private fun phrase(startMs: Long, isMe: Boolean = true) =
        PhraseEntity(callId = 1, speaker = 0, isMe = isMe, startMs = startMs, durationMs = 500, text = "x")

    @Test
    fun filesTellWhatIsReallyThere() = runTest {
        val m4a = tmp.newFile("call.m4a"); val flac = tmp.newFile("call.flac")
        val sides = listOf("me", "other").map { side -> tmp.newFile("call.$side.m4a").apply { writeBytes(byteArrayOf(1)) } }
        val dao = FakeCallDao()
        val id = dao.insert(call(audio = m4a.path).copy(originalPath = flac.path, status = CallStatus.RECORDED))
        assertEquals(CallFiles(m4a, flac, sides, loaded = true), viewModel(id, dao = dao).files.first { it.loaded })
        val without = dao.insert(call(audio = File(tmp.root, "pryc.m4a").path))
        assertEquals(CallFiles(loaded = true), viewModel(without, dao = dao).files.first { it.loaded })
    }

    @Test
    fun deletedCallTakesItsFilesAlong() = runTest {
        val m4a = tmp.newFile("del.m4a"); val levels = tmp.newFile("del.lev")
        val dao = FakeCallDao()
        val id = dao.insert(call(audio = m4a.path).copy(status = CallStatus.RECORDED))
        val done = kotlinx.coroutines.CompletableDeferred<Unit>()
        viewModel(id, dao = dao).delete { done.complete(Unit) }
        done.await()
        assertEquals(listOf(false, false), listOf(m4a.exists(), levels.exists()))
        assertNull(dao.getById(id))
        assertEquals(listOf(id), cleared)
    }

    @Test
    fun retryEnqueuesFinalizationOnce() = runTest {
        val finalizer = FakeFinalizer()
        val dao = FakeCallDao()
        val id = dao.insert(CallEntity(startedAt = 1, audioSource = AudioSourceOption.MIC, speakerMethod = SpeakerMethod.OFF, status = CallStatus.FAILED, errorMessage = "Převod zvuku se nepovedl"))
        val vm = viewModel(id, finalizer, dao)
        vm.retry(); vm.retry()
        assertEquals(listOf(id), finalizer.enqueued)
        assertEquals(CallStatus.FINALIZING, dao.getById(id)!!.status)
        assertNull(dao.getById(id)!!.errorMessage)
    }

    @Test
    fun deletedCallIsMissingAndLeavesNoNotification() = runTest {
        val vm = viewModel(7)
        vm.delete {}
        assertEquals(listOf(7L), cleared)
        assertEquals(true, vm.missing.first { it })
    }

    /** Průběh přepisu jiného hovoru obrazovku tohoto hovoru nepřekresluje. */
    @Test
    fun showsOnlyItsOwnLocalRun() = runTest {
        val dao = FakeCallDao()
        val id = dao.insert(call(audio = File(tmp.root, "call_1.m4a").path))
        val runs = kotlinx.coroutines.flow.MutableStateFlow<cz.hnizdil.callrecorder.local.LocalRun?>(null)
        val vm = CallDetailViewModel(
            id, dao, CallStorage(tmp.root), FakeFinalizer(), transcripts, db.summaryDao(),
            requestTranscript = { _, _ -> }, requestSummary = { _, _ -> }, clearNotifications = {}, runs = runs,
        )
        backgroundScope.launch { vm.localRun.collect {} }
        fun run(recording: String) = cz.hnizdil.callrecorder.local.LocalRun(recording, null, 1, 2, true, 0, 0, 0, 0)
        runs.value = run("call_2")
        testScheduler.runCurrent()
        assertNull(vm.localRun.value)
        runs.value = run("call_1")
        testScheduler.runCurrent()
        assertEquals("call_1", vm.localRun.value?.recording)
    }

    /** Hovor i to, jestli ještě existuje, vychází z jednoho dotazu. */
    @Test
    fun callIsObservedOnce() = runTest {
        val dao = FakeCallDao()
        val vm = CallDetailViewModel(
            7, dao, CallStorage(tmp.root), FakeFinalizer(), transcripts, db.summaryDao(),
            requestTranscript = { _, _ -> }, requestSummary = { _, _ -> }, clearNotifications = {},
        )
        backgroundScope.launch { vm.call.collect {} }
        backgroundScope.launch { vm.missing.collect {} }
        testScheduler.runCurrent()
        assertEquals(1, dao.observers)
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
        db.summaryDao().replace(id, transcripts.getPhrases(id), SummaryEntity(id, "T", "S", emptyList()), emptyList(), emptyList())
        viewModel(id).swapSpeakers().join()
        assertEquals(false, transcripts.observePhrases(id).first { !it.single().isMe }.single().isMe)
        // „Moje“ úkoly a úkoly druhé strany se tím také prohodily.
        assertEquals(listOf(id), summaryRequested)
        // Bez Azure by hotové shrnutí jen nahradila chyba.
        viewModel(id, settings = AzureSettings()).swapSpeakers().join()
        assertEquals(listOf(id), summaryRequested)
        // Hovor bez shrnutí by kvůli prohození začal platit za nové.
        val plain = db.callDao().insert(call().copy(id = 0))
        transcripts.replace(plain, listOf(phrase(0, isMe = true).copy(callId = plain)))
        db.summaryDao().setStatus(plain, StepStatus.NONE, null)
        viewModel(plain).swapSpeakers().join()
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

    /** Přepis v telefonu jen při nabíjení: hovor ve frontě řekne, na co čeká. */
    @Test
    fun queuedInPhoneWaitsForCharger() {
        val queued = call().copy(status = CallStatus.RECORDED, transcriptStatus = StepStatus.QUEUED)
        assertEquals(
            Progress("Přepíše se, až bude telefon nabíjet", working = true),
            progress(queued, false, false, inPhone = true, waitsForCharger = true),
        )
        assertEquals("Čeká na přepis", progress(queued, false, false, inPhone = true)!!.text)
    }

    /** Bez Azure i modelu by „Přepsat“ i „Zkusit znovu“ jen dokola končily chybou; tlačítko vede do nastavení. */
    @Test
    fun withoutServiceLeadsToSetUp() {
        val new = call().copy(status = CallStatus.RECORDED)
        for (status in listOf(StepStatus.NONE, StepStatus.FAILED)) {
            assertEquals(Action.SET_UP, progress(new.copy(transcriptStatus = status), false, false, canTranscribe = false)?.action)
        }
        assertNull("hotový hovor nic nepotřebuje", progress(new.copy(transcriptStatus = StepStatus.DONE), true, true, canTranscribe = false))
    }

    /** Před odesláním soukromého hovoru musí být jasné, co a komu odejde. */
    @Test
    fun sendingNamesTheRecipient() {
        assertTrue("Googlu" in sendingText(Action.TRANSCRIBE_PRIVATE, gemini = true))
        assertFalse("Googlu" in sendingText(Action.TRANSCRIBE_PRIVATE, gemini = false))
        assertTrue(sendingText(Action.SUMMARIZE_PRIVATE, gemini = true).startsWith("Text přepisu a jméno nebo číslo kontaktu se pošlou do Azure"))
        assertTrue("do OpenAI" in sendingText(Action.SUMMARIZE_PRIVATE, gemini = false, SummaryService.OPENAI))
        val both = sendingText(Action.TRANSCRIBE_PRIVATE, gemini = false, SummaryService.OPENAI)
        assertTrue(both, "do Azure k přepsání" in both && "do OpenAI ke shrnutí" in both)
        assertFalse("shrnutí" in sendingText(Action.TRANSCRIBE_PRIVATE, gemini = false, SummaryService.LOCAL))
    }

    /** Model pro přepis v telefonu ještě není: hovor ve frontě řekne, že čeká na něj. */
    @Test
    fun queuedInPhoneWaitsForModel() {
        val queued = call().copy(status = CallStatus.RECORDED, transcriptStatus = StepStatus.QUEUED)
        assertEquals("Přepíše se, až se stáhne model", progress(queued, false, false, inPhone = true, canTranscribe = false)!!.text)
        assertNull("ruční pokus čeká, i když Azure připojený není", progress(queued, false, false, canTranscribe = false)!!.action)
    }

    /** Opakování nepovedeného shrnutí soukromého hovoru se nejdřív zeptá; obyčejné „Zkusit znovu“ by ho tiše poslalo. */
    @Test
    fun privateFailedSummaryAsksBeforeSending() {
        val failed = call().copy(status = CallStatus.RECORDED, localOnly = true, transcriptStatus = StepStatus.DONE, summaryStatus = StepStatus.FAILED)
        assertEquals(Action.SUMMARIZE_PRIVATE, progress(failed, true, false)!!.action)
        assertEquals(Action.RETRY_SUMMARY, progress(failed.copy(sendApproved = true), true, false)!!.action)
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
        // Shrnutí soukromého hovoru se ptá zvlášť („Přesto shrnout“), tlačítko ho nesmí slibovat.
        assertEquals(Action.TRANSCRIBE_ONLY, progress(private, false, false, inPhone = true)?.action)
        assertEquals(Action.TRANSCRIBE_ONLY, progress(private, false, false, inPhone = true, summarizes = false)?.action)
    }

    /** Po pokusném přepisu v telefonu by obyčejné tlačítko soukromý hovor bez varování odeslalo. */
    @Test
    fun privateCallIsNotSentByPlainButton() {
        val private = call().copy(status = CallStatus.RECORDED, localOnly = true)
        val failed = private.copy(transcriptStatus = StepStatus.FAILED)
        assertEquals(Action.TRANSCRIBE_PRIVATE, progress(failed, false, false)?.action)
        assertEquals("v telefonu se nic neposílá", Action.RETRY_TRANSCRIPT, progress(failed, false, false, inPhone = true)?.action)
        assertEquals("odeslání už je potvrzené", Action.RETRY_TRANSCRIPT, progress(failed.copy(sendApproved = true), false, false, mayHear = true)?.action)
        val transcribed = private.copy(transcriptStatus = StepStatus.DONE)
        assertEquals(Action.SUMMARIZE_PRIVATE, progress(transcribed, true, false)?.action)
        assertEquals("shrnutí dělá vždy Azure", Action.SUMMARIZE_PRIVATE, progress(transcribed, true, false, inPhone = true)?.action)
        assertEquals(Action.SUMMARIZE, progress(transcribed.copy(sendApproved = true), true, false)?.action)
    }

    @Test
    fun summaryIsNotOfferedWithoutAzure() {
        val transcribed = call().copy(status = CallStatus.RECORDED, transcriptStatus = StepStatus.DONE)
        assertEquals(Action.SUMMARIZE, progress(transcribed, true, false)?.action)
        assertEquals("nabídne výběr, ne tlačítko, které skončí chybou", Action.SET_UP, progress(transcribed, true, false, summarizes = false)?.action)
        assertNull("bez shrnutí schválně", progress(transcribed, true, false, summarizes = false, summaryService = SummaryService.NONE))
        val failed = transcribed.copy(summaryStatus = StepStatus.FAILED, summaryError = "Klíč k Azure neplatí")
        assertEquals("stejný klíč by dopadl stejně", Action.SET_UP, progress(failed, true, false, keyRejected = true)?.action)
    }

    @Test
    fun contactIsOfferedUntilItIsSavedOrRefused() = runTest {
        val unknown = call().copy(status = CallStatus.RECORDED, phoneNumber = "+420777123456")
        val id = db.callDao().insert(unknown)
        db.contactSuggestionDao().save(ContactSuggestion(id, ContactDetails(name = "Petr Malý")))
        val settings = kotlinx.coroutines.flow.MutableStateFlow(AzureSettings())
        val vm = CallDetailViewModel(
            id, db.callDao(), CallStorage(tmp.root), FakeFinalizer(), transcripts, db.summaryDao(),
            requestTranscript = { _, _ -> }, requestSummary = { _, _ -> }, clearNotifications = {}, settings = settings, suggestions = db.contactSuggestionDao(),
        )
        backgroundScope.launch { vm.offeredContact.collect {} }
        assertEquals("Petr Malý", vm.offeredContact.first { it != null }!!.name)
        settings.value = AzureSettings(suggestContacts = false)
        vm.offeredContact.first { it == null }
        settings.value = AzureSettings()
        vm.offeredContact.first { it != null }
        db.contactSuggestionDao().refuse(RefusedContact("777 123 456"))
        vm.offeredContact.first { it == null }
        db.openHelper.writableDatabase.execSQL("DELETE FROM refused_contacts")
        db.contactSuggestionDao().save(ContactSuggestion(id, ContactDetails(name = "Petr Malý ml.")))
        db.callDao().setContactName("+420777123456", "Petr Malý")
        vm.offeredContact.first { it == null }
    }

    @Test
    fun contactCardShowsOnlyWhatIsKnown() {
        assertEquals(listOf("Petr Malý", "topenář, Teplo", "Opravuje kotel."), contactLines(ContactDetails("Petr Malý", "Teplo", "topenář", note = "Opravuje kotel.")))
        assertEquals(listOf("Teplo"), contactLines(ContactDetails(company = "Teplo")))
    }
}
