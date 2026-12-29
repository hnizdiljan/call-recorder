package cz.hnizdil.callrecorder.processing

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cz.hnizdil.callrecorder.data.AppDatabase
import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.CallStorage
import cz.hnizdil.callrecorder.data.ContactDetails
import cz.hnizdil.callrecorder.data.ContactRules
import cz.hnizdil.callrecorder.data.PrivacyRule
import cz.hnizdil.callrecorder.data.StepStatus
import cz.hnizdil.callrecorder.data.mayRead
import cz.hnizdil.callrecorder.data.onlyMyVoice
import cz.hnizdil.callrecorder.data.speakersKnown
import cz.hnizdil.callrecorder.settings.Account
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.AzureSettingsStore
import cz.hnizdil.callrecorder.settings.MicMode
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import cz.hnizdil.callrecorder.settings.SummaryService
import cz.hnizdil.callrecorder.settings.TranscriptService
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class FakeAzureSettingsStore(initial: AzureSettings = AzureSettings()) : AzureSettingsStore {
    private val state = MutableStateFlow(initial)
    override val settings: Flow<AzureSettings> = state
    var failWith: Exception? = null
    override suspend fun current(): AzureSettings { failWith?.let { throw it }; return state.value }
    override suspend fun update(transform: (AzureSettings) -> AzureSettings) { state.value = transform(state.value) }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TranscriptionProcessorTest {
    @get:Rule val tmp = TemporaryFolder()
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
        .allowMainThreadQueries().build()
    private val calls = db.callDao()
    private val transcripts = db.transcriptDao()
    private val azure = FakeAzureSettingsStore(AzureSettings("https://a.cognitiveservices.azure.com", "klic", vocabulary = listOf("Contoso")))
    private val enqueued = mutableListOf<Pair<Long, Boolean>>()
    private val failures = mutableListOf<String>()
    private val summarized = mutableListOf<Long>()
    private var summaryError: Exception? = null
    private var playable = true

    private val sentFiles = mutableListOf<String>()
    private val sentLocally = mutableListOf<String>()
    private val queuedLocally = mutableListOf<Long>()
    /** Zařazené do fronty v telefonu s čekáním na nabíječku. */
    private val queuedForCharger = mutableListOf<Long>()
    /** Ruční pokusy o přepis v telefonu. */
    private val trials = mutableListOf<Long>()
    private var modelReady = true
    private val sentToGemini = mutableListOf<String>()
    private var sentPhrases = emptyList<String>()
    private var answer: suspend (File) -> List<TranscribedPhrase> =
        { listOf(TranscribedPhrase(0, 0, 500, "Haló?"), TranscribedPhrase(1, 600, 500, "Dobrý den.")) }

    private val processor by lazy {
        TranscriptionProcessor(
            calls, transcripts, CallStorage(tmp.root), azure,
            transcriber = { audio, _, phrases -> sentFiles += audio.name; sentPhrases = phrases; answer(audio) },
            gemini = { audio, _, _ -> sentToGemini += audio.name; answer(audio) },
            scheduler = { id, restart -> enqueued += id to restart },
            summaryScheduler = { id, _ -> summaryError?.let { throw it }; summarized += id },
            notifier = { _, message -> failures += message },
            isPlayable = { _, _ -> playable },
            local = { audio, _, _ -> sentLocally += audio.name; answer(audio) },
            localReady = { it == "parakeet-ultra" && modelReady },
            localScheduler = { id, _ -> queuedLocally += id },
            chargingScheduler = { id, _ -> queuedLocally += id; queuedForCharger += id },
            trialScheduler = { id, _ -> queuedLocally += id; trials += id },
            hasWork = { it in queuedLocally },
            isTrial = { it in trials },
            backUp = { backedUp += it },
        )
    }

    private val backedUp = mutableListOf<Long>()

    private suspend fun useLocal(model: String = "parakeet-ultra") =
        azure.update { AzureSettings(transcriptService = TranscriptService.LOCAL, localModel = model) }

    @After fun close() = db.close()

    private suspend fun insertCall(silent: Boolean = false, status: CallStatus = CallStatus.RECORDED, duration: Int? = null): Long {
        val m4a = File(tmp.root, "a.m4a").apply { writeText("m4a") }
        val flac = File(tmp.root, "a.flac").apply { writeText("flac") }
        return calls.insert(
            CallEntity(
                startedAt = 1, audioPath = m4a.path, originalPath = flac.path, contactName = "Jan Novák",
                direction = CallDirection.OUTGOING, silentWarning = silent, status = status, durationSec = duration,
                audioSource = AudioSourceOption.VOICE_RECOGNITION, speakerMethod = SpeakerMethod.OFF,
            ),
        )
    }

    private suspend fun call(id: Long) = calls.getById(id)!!
    private suspend fun texts(id: Long) = transcripts.observePhrases(id).first().map { it.isMe to it.text }

    @Test
    fun successSavesPhrasesAndDeletesBackup() = runTest {
        val id = insertCall()
        assertEquals(Outcome.DONE, processor.run(id))
        assertEquals(listOf(false to "Haló?", true to "Dobrý den."), texts(id))
        assertEquals(StepStatus.DONE, call(id).transcriptStatus)
        assertEquals(listOf("a.m4a"), sentFiles)
        assertEquals(listOf("Jan Novák", "Contoso"), sentPhrases)
        assertEquals(listOf(id), summarized)
        assertNull(call(id).originalPath)
        assertFalse(File(tmp.root, "a.flac").exists())
        assertTrue(File(tmp.root, "a.m4a").exists())
    }

    /** Uživatel požádal o nový přepis. */
    private suspend fun again(id: Long): Outcome { processor.request(id); return processor.run(id) }

    /** Úloha skončila, ale systém její výsledek nezapsal a spustil ji znovu; podruhé se neplatí. */
    @Test
    fun finishedTranscriptIsNotPaidTwice() = runTest {
        val id = insertCall()
        processor.run(id)
        assertEquals(Outcome.DONE, processor.run(id))
        assertEquals(listOf("a.m4a"), sentFiles)
    }

    /** Bez shrnutí by se text do zálohy nikdy nedostal a hovor by navždy čekal na shrnutí. */
    @Test
    fun transcriptWithoutSummaryIsBackedUp() = runTest {
        useLocal()
        val id = insertCall()
        processor.run(id)
        assertEquals(StepStatus.NONE, call(id).summaryStatus)
        assertEquals(listOf(id), backedUp)
        assertTrue(summarized.isEmpty())
    }

    @Test
    fun privateCallIsSummarizedAutomaticallyOnlyInPhone() = runTest {
        useLocal()
        azure.update { it.copy(summaryService = SummaryService.LOCAL) }
        val id = insertCall()
        calls.update(call(id).copy(localOnly = true))
        processor.run(id)
        assertEquals(listOf(id), summarized)
    }

    /** Hovory nahrané, než se model nebo jeho knihovna stáhne, se po stažení přepíšou samy. */
    @Test
    fun callRecordedBeforeModelIsReadyWaits() = runTest {
        useLocal()
        modelReady = false
        val id = insertCall()
        processor.startAfterRecording(id)
        assertEquals(StepStatus.QUEUED, call(id).transcriptStatus)
        assertTrue(queuedLocally.isEmpty())
        modelReady = true
        processor.reroute()
        assertEquals(listOf(id), queuedLocally)
    }

    /** Další hovory pouští ten dokončený; smazaný uprostřed práce by jinak frontu v telefonu zastavil. */
    @Test
    fun deletedCallLetsTheNextOneGo() = runTest {
        useLocal()
        val gone = insertCall(); val next = insertCall()
        listOf(gone, next).forEach { transcripts.setStatus(it, StepStatus.QUEUED, null) }
        answer = { calls.delete(call(gone)); throw CancellationException() }
        runCatching { processor.run(gone) }
        assertEquals(listOf(next), queuedLocally)
    }

    /** Doporučený model přepisuje společnou nahrávku; když nejde přečíst, zkusí se původní zvuk i u něj. */
    @Test
    fun inPhoneModelFallsBackToTheOriginal() = runTest {
        useLocal()
        val id = insertCall()
        calls.update(call(id).copy(micMode = MicMode.DIRECT))
        val (me, other) = listOf<Byte>(-20, -80) to listOf<Byte>(-80, -20)
        File(tmp.root, "a.lev").writeBytes(byteArrayOf(2) + List(10) { me }.flatten() + List(10) { other }.flatten())
        answer = {
            if (it.extension == "m4a") throw ServiceException.BadAudio("Nahrávka nejde přečíst")
            listOf(TranscribedPhrase(null, 0, 600, "Haló?", listOf(SpokenWord(100, 500, "Haló?"))))
        }
        assertEquals(Outcome.DONE, processor.run(id))
        assertEquals(listOf("a.m4a", "a.flac"), sentLocally)
        assertTrue("jediná čitelná kopie zůstává", File(tmp.root, "a.flac").exists())
    }

    /** Dlouhý hovor jde i s Gemini do Azure, neplatný klíč ke Gemini se ho netýká. */
    @Test
    fun badGeminiKeyLeavesCallsForAzure() = runTest {
        azure.update { it.copy(transcriptService = TranscriptService.GEMINI, geminiKey = "g") }
        val short = insertCall(duration = 60); val long = insertCall(duration = 3_600); val trial = insertCall(duration = 60)
        listOf(short, long).forEach { transcripts.setStatus(it, StepStatus.QUEUED, null) }
        processor.requestInPhone(trial)
        answer = { throw ServiceException.BadKey("Klíč ke Gemini neplatí") }
        processor.run(short)
        assertEquals(StepStatus.FAILED, call(short).transcriptStatus)
        assertEquals(StepStatus.QUEUED, call(long).transcriptStatus)
        assertEquals("ruční pokus v telefonu klíč nepotřebuje", StepStatus.QUEUED, call(trial).transcriptStatus)
        assertEquals(Account.GEMINI, azure.current().rejectedKey)
        answer = { listOf(TranscribedPhrase(0, 0, 500, "Haló?")) }
        assertEquals(Outcome.DONE, again(short))
        assertNull("klíč zase platí", azure.current().rejectedKey)
    }

    /** Systém zastavil úlohu mezi uložením přepisu a tím, co na něj navazuje. */
    @Test
    fun repeatedJobFinishesWhatFollowsTheTranscript() = runTest {
        val id = insertCall()
        summaryError = IllegalStateException("zastaveno")
        processor.run(id)
        assertTrue(summarized.isEmpty())
        summaryError = null
        processor.run(id)
        assertEquals(listOf(id), summarized)
        processor.giveUp(id)
        assertEquals("hotový přepis se nezmění na chybu", StepStatus.DONE, call(id).transcriptStatus)
        assertTrue(failures.isEmpty())
    }

    /** Jeden neplatný klíč = jedno upozornění, ne jedno za každý čekající hovor. */
    @Test
    fun badKeyStopsTheWholeQueue() = runTest {
        val ids = List(3) { insertCall().also { id -> transcripts.setStatus(id, StepStatus.QUEUED, null) } }
        answer = { throw ServiceException.BadKey("Klíč k Azure neplatí") }
        assertEquals(Outcome.FAILED, processor.run(ids[0]))
        assertEquals(listOf("Klíč k Azure neplatí"), failures)
        assertTrue(ids.all { call(it).transcriptStatus == StepStatus.FAILED && call(it).transcriptError == "Klíč k Azure neplatí" })
        assertTrue(enqueued.isEmpty())
    }

    /** Soukromí zapnuté během přepisu zastaví další odesílání, tady původní zvuk místo nečitelného. */
    @Test
    fun callMadePrivateDuringTranscriptionIsNotSentAgain() = runTest {
        val id = insertCall()
        answer = { calls.keepInPhone(id); throw ServiceException.BadAudio() }
        assertEquals(Outcome.DONE, processor.run(id))
        assertEquals(listOf("a.m4a"), sentFiles)
        assertEquals(StepStatus.NONE, call(id).transcriptStatus)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun statusIsRunningWhileWaiting() = runTest {
        val id = insertCall()
        var seen: StepStatus? = null
        answer = { seen = call(id).transcriptStatus; emptyList() }
        processor.run(id)
        assertEquals(StepStatus.RUNNING, seen)
    }

    /** Bez řeči je hotovo, ale záloha zůstane – přepis nemá čím ji nahradit. */
    @Test
    fun recordingWithoutSpeechIsDoneAndKeepsBackup() = runTest {
        val id = insertCall()
        answer = { emptyList() }
        assertEquals(Outcome.DONE, processor.run(id))
        assertEquals(StepStatus.DONE, call(id).transcriptStatus)
        assertTrue(File(tmp.root, "a.flac").exists())
        assertTrue(failures.isEmpty())
        assertTrue(summarized.isEmpty())
    }

    /** Hotový přepis nesmí zkazit to, že se nepodařilo naplánovat shrnutí. */
    @Test
    fun unscheduledSummaryDoesNotFailTranscript() = runTest {
        val id = insertCall()
        summaryError = IllegalStateException("workmanager")
        assertEquals(Outcome.DONE, processor.run(id))
        assertEquals(StepStatus.DONE, call(id).transcriptStatus)
        assertEquals(StepStatus.QUEUED, call(id).summaryStatus)
    }

    @Test
    fun rejectedM4aFallsBackToOriginal() = runTest {
        val id = insertCall()
        val ok = answer
        answer = { if (it.extension == "m4a") throw ServiceException.BadAudio() else ok(it) }
        assertEquals(Outcome.DONE, processor.run(id))
        assertEquals(listOf("a.m4a", "a.flac"), sentFiles)
        assertEquals(2, texts(id).size)
    }

    @Test
    fun bothFormatsRejectedIsFailure() = runTest {
        val id = insertCall()
        answer = { throw ServiceException.BadAudio() }
        assertEquals(Outcome.FAILED, processor.run(id))
        assertEquals("Azure nepřečetl nahrávku", call(id).transcriptError)
        assertTrue(File(tmp.root, "a.flac").exists())
    }

    @Test
    fun temporaryProblemWaitsForRetryWithoutAlert() = runTest {
        val id = insertCall()
        answer = { throw ServiceException.Temporary("Spojení s Azure se přerušilo") }
        assertEquals(Outcome.RETRY, processor.run(id))
        assertEquals(StepStatus.QUEUED, call(id).transcriptStatus)
        assertTrue(failures.isEmpty())
        processor.giveUp(id)
        assertEquals(StepStatus.FAILED, call(id).transcriptStatus)
        assertEquals("Spojení s Azure se přerušilo", call(id).transcriptError)
        assertEquals(listOf("Spojení s Azure se přerušilo"), failures)
    }

    @Test
    fun rejectionFailsWithAlertAndKeepsOldTranscript() = runTest {
        val id = insertCall()
        processor.run(id)
        answer = { throw ServiceException.Rejected("Klíč k Azure neplatí") }
        assertEquals(Outcome.FAILED, again(id))
        assertEquals(StepStatus.FAILED, call(id).transcriptStatus)
        assertEquals(listOf("Klíč k Azure neplatí"), failures)
        assertEquals(2, texts(id).size)
    }

    @Test
    fun unexpectedErrorFailsInsteadOfHanging() = runTest {
        val id = insertCall()
        answer = { throw IllegalStateException("podrobnosti") }
        assertEquals(Outcome.FAILED, processor.run(id))
        assertEquals("Přepis selhal (IllegalStateException)", call(id).transcriptError)
    }

    @Test
    fun cancellationIsNotAFailure() = runTest {
        val id = insertCall()
        answer = { throw CancellationException() }
        assertTrue(runCatching { processor.run(id) }.exceptionOrNull() is CancellationException)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun callDeletedDuringTranscriptionLeavesNothing() = runTest {
        val id = insertCall()
        val ok = answer
        answer = { calls.delete(call(id)); ok(it) }
        assertEquals(Outcome.DONE, processor.run(id))
        assertTrue(texts(id).isEmpty())
        assertEquals(Outcome.DONE, processor.run(id))
        assertTrue(failures.isEmpty())
    }

    @Test
    fun missingRecordingOrSettingsIsFailure() = runTest {
        val id = insertCall()
        File(tmp.root, "a.m4a").delete()
        assertEquals(Outcome.FAILED, processor.run(id))
        assertEquals("Nahrávka chybí", call(id).transcriptError)
        azure.update { AzureSettings() }
        assertEquals(Outcome.FAILED, again(id))
        assertEquals("Chybí připojení k Azure", call(id).transcriptError)
        assertTrue(sentFiles.isEmpty())
    }

    @Test
    fun newRecordingIsQueuedOnce() = runTest {
        val id = insertCall()
        processor.startAfterRecording(id)
        processor.startAfterRecording(id)
        assertEquals(listOf(id to false), enqueued)
        assertEquals(StepStatus.QUEUED, call(id).transcriptStatus)
    }

    @Test
    fun newRecordingIsNotSentWhenItShouldNotBe() = runTest {
        processor.startAfterRecording(insertCall(silent = true))
        processor.startAfterRecording(insertCall(status = CallStatus.FAILED))
        processor.startAfterRecording(99)
        azure.update { it.copy(autoTranscribe = false) }
        processor.startAfterRecording(insertCall())
        azure.update { AzureSettings() }
        processor.startAfterRecording(insertCall())
        assertTrue(enqueued.isEmpty())
    }

    private suspend fun recordOnly() = azure.update { it.copy(transcriptService = TranscriptService.NONE) }

    /** Původní zvuk se jinak maže až po přepisu, v tomto režimu by se tedy hromadil navždy. */
    @Test
    fun withoutTranscriptsOnlyThePlayableRecordingStays() = runTest {
        recordOnly()
        val id = insertCall()
        processor.startAfterRecording(id)
        assertTrue(enqueued.isEmpty())
        assertNull(call(id).originalPath)
        assertFalse(File(tmp.root, "a.flac").exists())
        assertTrue(File(tmp.root, "a.m4a").exists())
    }

    @Test
    fun withoutTranscriptsDamagedRecordingKeepsItsOriginal() = runTest {
        recordOnly()
        playable = false
        val id = insertCall()
        processor.startAfterRecording(id)
        assertTrue(File(tmp.root, "a.flac").exists())
        assertEquals(File(tmp.root, "a.flac").path, call(id).originalPath)
    }

    /** Přepis zařazený před vypnutím se už nesmí odeslat. */
    @Test
    fun turningTranscriptsOffStopsWaitingCall() = runTest {
        val id = insertCall()
        processor.request(id)
        recordOnly()
        assertEquals(Outcome.DONE, processor.run(id))
        assertTrue(sentFiles.isEmpty())
        assertEquals(StepStatus.NONE, call(id).transcriptStatus)
    }

    @Test
    fun manualRequestRestartsFailedCall() = runTest {
        val id = insertCall(silent = true)
        transcripts.setStatus(id, StepStatus.FAILED, "chyba")
        processor.request(id)
        assertEquals(listOf(id to true), enqueued)
        assertEquals(StepStatus.QUEUED, call(id).transcriptStatus)
        assertNull(call(id).transcriptError)
    }

    @Test
    fun recoveryResumesUnfinishedOnly() = runTest {
        val queued = insertCall(); val running = insertCall(); val failed = insertCall()
        transcripts.setStatus(queued, StepStatus.QUEUED, null)
        transcripts.setStatus(running, StepStatus.RUNNING, null)
        transcripts.setStatus(failed, StepStatus.FAILED, "x")
        processor.recover()
        assertEquals("rozpracovaný jde první", listOf(running to false, queued to false), enqueued)
    }

    /** Špatné M4A nesmí zůstat jedinou kopií hovoru. */
    @Test
    fun backupStaysWhenM4aWasUnreadable() = runTest {
        val id = insertCall()
        val ok = answer
        answer = { if (it.extension == "m4a") throw ServiceException.BadAudio() else ok(it) }
        processor.run(id)
        assertTrue(File(tmp.root, "a.flac").exists())
        assertTrue(call(id).originalPath != null)
    }

    @Test
    fun emptyResultDoesNotEraseExistingTranscript() = runTest {
        val id = insertCall()
        processor.run(id)
        answer = { emptyList() }
        assertEquals(Outcome.FAILED, again(id))
        assertEquals(2, texts(id).size)
        assertEquals("V nahrávce nebyla rozpoznaná řeč, zůstal původní přepis", call(id).transcriptError)
    }

    /** Zastavený pokus (ztráta sítě, časový limit) nesmí navždy hlásit, že se přepisuje. */
    @Test
    fun interruptedRunGoesBackToQueue() = runTest {
        val id = insertCall()
        answer = { throw CancellationException() }
        runCatching { processor.run(id) }
        assertEquals(StepStatus.QUEUED, call(id).transcriptStatus)
    }

    @Test
    fun unreadableSettingsAreReportedAtTheCall() = runTest {
        val id = insertCall(); val recorded = insertCall()
        azure.failWith = IllegalStateException("keystore")
        assertEquals(Outcome.FAILED, processor.run(id))
        processor.startAfterRecording(recorded)
        assertEquals(StepStatus.FAILED, call(id).transcriptStatus)
        assertEquals(StepStatus.FAILED, call(recorded).transcriptStatus)
        assertEquals(2, failures.size)
    }

    @Test
    fun headsetCall_onlyVoiceIsSavedAsMine() = runTest {
        val id = insertCall()
        calls.update(call(id).copy(headsetWarning = true))
        answer = { listOf(TranscribedPhrase(0, 0, 500, "Jsem v autě.")) }
        processor.run(id)
        assertEquals(listOf(true to "Jsem v autě."), texts(id))
    }

    @Test
    fun requestMissing_queuesOnlyCallsWithoutTranscript() = runTest {
        val missing = insertCall()
        val failed = insertCall().also { transcripts.setStatus(it, StepStatus.FAILED, "x") }
        insertCall(silent = true)
        insertCall(status = CallStatus.RECORDING)
        insertCall().also { transcripts.setStatus(it, StepStatus.DONE, null) }
        insertCall().also { transcripts.setStatus(it, StepStatus.RUNNING, null) }
        assertEquals(2, processor.requestMissing())
        assertEquals(setOf(missing, failed), enqueued.map { it.first }.toSet())
        assertEquals(StepStatus.QUEUED, call(missing).transcriptStatus)
        assertEquals(0, processor.requestMissing())
    }

    private suspend fun chooseGemini(key: String = "gemini") =
        azure.update { it.copy(transcriptService = TranscriptService.GEMINI, geminiKey = key) }

    @Test
    fun chosenGeminiGetsShortCalls() = runTest {
        chooseGemini()
        processor.run(insertCall(duration = 899))
        assertEquals(listOf("a.m4a") to emptyList<String>(), sentToGemini to sentFiles)
    }

    /** Delší nahrávky Gemini nerozdělí na mluvčí; u neznámé délky to nejde vyloučit. */
    @Test
    fun longOrUnknownCallsGoToAzure() = runTest {
        chooseGemini()
        processor.run(insertCall(duration = 900))
        processor.run(insertCall(duration = null))
        assertEquals(emptyList<String>() to listOf("a.m4a", "a.m4a"), sentToGemini to sentFiles)
    }

    @Test
    fun geminiIsUsedOnlyWhenChosenAndConnected() = runTest {
        azure.update { it.copy(geminiKey = "gemini") }
        processor.run(insertCall(duration = 60))
        chooseGemini(key = "")
        processor.run(insertCall(duration = 60))
        assertEquals(emptyList<String>(), sentToGemini)
    }

    private val carMic = "vstup XX:XX:XX:XX:12:34; My Car XX:XX:XX:XX:12:34 kanály [0:1, 1:1]"

    /** V autě nahrává mikrofon auta jen uživatele; rozpoznávání přesto někdy slyší dva mluvčí. */
    @Test
    fun everyVoiceFromCarMicrophoneIsTheUser() = runTest {
        val id = insertCall()
        calls.update(call(id).copy(micDetail = carMic))
        processor.run(id)
        assertTrue(texts(id).isNotEmpty() && texts(id).all { it.first })
    }

    @Test
    fun onlyBluetoothInputMeansOnlyMyVoice() = runTest {
        val call = call(insertCall())
        assertTrue(call.copy(micDetail = carMic).onlyMyVoice)
        assertTrue(call.copy(micDetail = "vstup 0A:1B:2C:3D:4E:5F; ").onlyMyVoice)
        for (detail in listOf(null, "vstup bottom; builtin_mic_1 bottom kanály [0:2, 1:2]", "vstup null; ")) assertEquals(false, call.copy(micDetail = detail).onlyMyVoice)
    }

    /** Přímý záznam: druhá strana je silnější a do uživatelovy věty chvíli mluví, věta přesto zůstává jemu. */
    @Test
    fun directRecordingUsesChannelsForSpeakers() = runTest {
        val id = insertCall()
        calls.update(call(id).copy(micMode = MicMode.DIRECT))
        val quiet = -88; val me = -30; val other = -14
        val blocks = List(10) { me to quiet } + List(20) { quiet to other } + List(6) { me to quiet } + List(4) { me to other }
        File(tmp.root, "a.lev").writeBytes(byteArrayOf(2) + blocks.flatMap { listOf(it.first.toByte(), it.second.toByte()) })
        answer = { listOf(TranscribedPhrase(0, 0, 1_000, "A"), TranscribedPhrase(1, 1_000, 2_000, "B"), TranscribedPhrase(0, 3_000, 1_000, "C")) }
        processor.run(id)
        assertEquals(listOf(true to "A", false to "B", true to "C"), texts(id))
    }

    /**
     * Stejné hlasitosti znamenají v každém režimu něco jiného: mikrofony slyší oba a rozhoduje rozdíl mezi nimi
     * (u ucha +4 a −2 dB), v přímém záznamu má každý svůj kanál. Řídí se tím, jak se hovor opravdu nahrál.
     */
    @Test
    fun microphoneRecordingKeepsItsOwnRule() = runTest {
        val id = insertCall()
        val blocks = List(10) { -46 to -50 } + List(10) { -62 to -60 }
        File(tmp.root, "a.lev").writeBytes(byteArrayOf(2) + blocks.flatMap { listOf(it.first.toByte(), it.second.toByte()) })
        answer = { listOf(TranscribedPhrase(0, 0, 1_000, "A"), TranscribedPhrase(1, 1_000, 1_000, "B")) }
        for (mode in listOf(MicMode.STEREO, MicMode.DEFAULT)) {
            calls.update(call(id).copy(micMode = mode))
            processor.run(id)
            assertEquals(listOf(true to "A", false to "B"), texts(id))
        }
    }

    /** Soukromý hovor odejde, jen když o to uživatel sám požádá. */
    @Test
    fun privateCallIsSentOnlyOnRequest() = runTest {
        val id = insertCall()
        calls.update(call(id).copy(localOnly = true))
        processor.startAfterRecording(id)
        assertEquals(emptyList<Any>(), enqueued)
        processor.run(id)
        assertEquals(emptyList<String>(), sentFiles)
        processor.request(id, approve = true)
        processor.run(id)
        assertEquals(listOf("a.m4a"), sentFiles)
    }

    private fun sides(vararg content: String) = CallStorage(tmp.root).sidesFor(File(tmp.root, "a.m4a")).zip(content).forEach { (file, text) -> file.writeText(text) }

    @Test
    fun directRecordingIsTranscribedBySides() = runTest {
        val id = insertCall()
        calls.update(call(id).copy(micMode = MicMode.DIRECT))
        sides("me", "other")
        answer = { audio ->
            if (".me." in audio.name) listOf(TranscribedPhrase(3, 2_000, 500, "Ano.")) else listOf(TranscribedPhrase(3, 0, 1_500, "Přijedete?"), TranscribedPhrase(4, 3_000, 500, "Dobře."))
        }
        assertEquals(Outcome.DONE, processor.run(id))
        assertEquals(listOf(false to "Přijedete?", true to "Ano.", false to "Dobře."), texts(id))
        assertEquals(setOf("a.me.m4a", "a.other.m4a"), sentFiles.toSet())
        assertNull("původní zvuk už není potřeba", call(id).originalPath)
        // Nový přepis jinou službou by bez stran hůř poznal, kdo mluví.
        assertTrue(File(tmp.root, "a.me.m4a").exists() && File(tmp.root, "a.other.m4a").exists())
    }

    @Test
    fun sidesAreOptionalAndHaveFallback() = runTest {
        val id = insertCall()
        calls.update(call(id).copy(micMode = MicMode.DIRECT))
        sides("me", "")
        processor.run(id)
        assertEquals("nedokončená strana", listOf("a.m4a"), sentFiles)
        sides("me", "other"); sentFiles.clear()
        answer = { audio -> if (audio.name == "a.m4a") listOf(TranscribedPhrase(0, 0, 500, "Haló?")) else throw ServiceException.BadAudio() }
        assertEquals(Outcome.DONE, again(id))
        assertEquals("nečitelné strany", "a.m4a", sentFiles.last())
        azure.update { it.copy(splitSides = false) }; sentFiles.clear()
        again(id)
        assertEquals("vypnuté v nastavení", listOf("a.m4a"), sentFiles)
    }

    /** Kontakt označený za soukromý uprostřed přepisu: další odeslání už neproběhne, ani při opakování. */
    @Test
    fun contactMadePrivateDuringTranscription() = runTest {
        val id = insertCall()
        val rules = ContactRules(db.contactRuleDao(), calls)
        answer = { rules.set("Jan Novák", emptyList(), PrivacyRule.LOCAL_ONLY); throw ServiceException.Temporary("výpadek") }
        assertEquals(Outcome.RETRY, processor.run(id))
        assertEquals(Outcome.DONE, processor.run(id))
        assertEquals(1, sentFiles.size)
        assertEquals(StepStatus.NONE, call(id).transcriptStatus)
    }

    @Test
    fun damagedRecordingKeepsItsOriginal() = runTest {
        val id = insertCall()
        calls.update(call(id).copy(micMode = MicMode.DIRECT))
        sides("me", "other"); playable = false
        processor.run(id)
        assertTrue(File(tmp.root, "a.flac").exists())
    }

    /** Přepis v telefonu nepotřebuje Azure a jde do vlastní fronty bez sítě. */
    @Test
    fun localTranscriptionNeedsNoAzureAndHasOwnQueue() = runTest {
        useLocal()
        val id = insertCall()
        processor.startAfterRecording(id)
        assertEquals(listOf(id), queuedLocally)
        assertTrue(enqueued.isEmpty())
        assertEquals(Outcome.DONE, processor.run(id))
        assertEquals(listOf("a.m4a"), sentLocally)
        assertTrue(sentFiles.isEmpty() && sentToGemini.isEmpty())
        assertEquals(StepStatus.DONE, call(id).transcriptStatus)
        processor.request(id)
        assertEquals(listOf(id, id), queuedLocally)
    }

    /** Model běží ve vlastním procesu, takže přerušený přepis po pádu aplikace naváže na hotové úseky. */
    @Test
    fun localTranscriptionInterruptedByCrashContinues() = runTest {
        useLocal()
        val id = insertCall()
        assertEquals(1, transcripts.setStatus(id, StepStatus.RUNNING, null))
        assertEquals(Outcome.DONE, processor.run(id))
        assertEquals(listOf("a.m4a"), sentLocally)
        assertEquals(StepStatus.DONE, call(id).transcriptStatus)
    }

    /** Přepis přes Azure po pádu aplikace jen naváže, nahrávka se pošle znovu. */
    @Test
    fun azureTranscriptionInterruptedByCrashContinues() = runTest {
        val id = insertCall()
        assertEquals(1, transcripts.setStatus(id, StepStatus.RUNNING, null))
        assertEquals(Outcome.DONE, processor.run(id))
        assertEquals(StepStatus.DONE, call(id).transcriptStatus)
    }

    /** Soukromý hovor z telefonu neodejde, a proto ho jde přepsat v telefonu. */
    @Test
    fun privateCallIsTranscribedLocally() = runTest {
        useLocal()
        val id = insertCall()
        calls.update(call(id).copy(localOnly = true))
        processor.startAfterRecording(id)
        assertEquals(listOf(id), queuedLocally)
        processor.run(id)
        assertEquals(listOf("a.m4a"), sentLocally)
        assertTrue(sentFiles.isEmpty())
    }

    /** Model se ještě stahuje: hovor počká ve frontě a po stažení se přepíše, místo aby selhal. */
    @Test
    fun missingModelWaitsForDownload() = runTest {
        useLocal()
        modelReady = false
        val id = insertCall()
        processor.startAfterRecording(id)
        assertTrue(queuedLocally.isEmpty())
        processor.request(id)
        assertEquals(Outcome.DONE, processor.run(id))
        assertEquals(StepStatus.QUEUED, call(id).transcriptStatus)
        assertTrue(failures.isEmpty() && sentLocally.isEmpty())
        modelReady = true
        processor.reroute()
        assertEquals(listOf(id, id), queuedLocally)
    }

    /** Hovory čekající na model se při každém otevření aplikace zbytečně nespouštějí; pustí je až stažení modelu. */
    @Test
    fun recoveryLeavesCallsWaitingForModel() = runTest {
        useLocal()
        modelReady = false
        val id = insertCall()
        transcripts.setStatus(id, StepStatus.QUEUED, null)
        processor.recover()
        assertTrue(queuedLocally.isEmpty())
    }

    /** Ruční pokus v telefonu přeřazení nepřebije: přepíše se v telefonu, jak si uživatel řekl. */
    @Test
    fun rerouteLeavesTrialsAlone() = runTest {
        val id = insertCall()
        processor.requestInPhone(id)
        useLocal()
        processor.reroute()
        assertEquals(listOf(id), queuedLocally)
        assertTrue(queuedForCharger.isEmpty())
    }

    /** Hovor čekající na model se přepíše s nastavením platným, až na něj přijde řada (třeba už vypnutý přepis). */
    @Test
    fun waitingCallUsesSettingsAtItsTurn() = kotlinx.coroutines.runBlocking {
        useLocal()
        val first = insertCall()
        val second = insertCall()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        answer = { release.await(); listOf(TranscribedPhrase(null, 0, 500, "Dobrý den.")) }
        transcripts.setStatus(first, StepStatus.QUEUED, null)
        transcripts.setStatus(second, StepStatus.QUEUED, null)
        val a = launch(kotlinx.coroutines.Dispatchers.Default) { processor.run(first) }
        while (call(first).transcriptStatus != StepStatus.RUNNING) kotlinx.coroutines.delay(10)
        val b = launch(kotlinx.coroutines.Dispatchers.Default) { processor.inPhone.run(second) }
        kotlinx.coroutines.delay(100)
        azure.update { it.copy(transcriptService = TranscriptService.NONE) }
        release.complete(Unit)
        a.join(); b.join()
        assertEquals(StepStatus.NONE, call(second).transcriptStatus)
        assertEquals(listOf("a.m4a"), sentLocally)
    }

    /** S vypnutým přepisem ruční požadavek nic neschvaluje. */
    @Test
    fun requestWithoutServiceApprovesNothing() = runTest {
        azure.update { it.copy(transcriptService = TranscriptService.NONE) }
        val id = insertCall()
        calls.update(call(id).copy(localOnly = true))
        processor.request(id)
        assertFalse(call(id).sendApproved)
    }

    /** Soukromý hovor přepsaný v telefonu se ke shrnutí sám nezařadí; shrnutí by ho poslalo pryč. */
    @Test
    fun privateCallTranscribedInPhoneIsNotSummarized() = runTest {
        azure.update { it.copy(transcriptService = TranscriptService.LOCAL, localModel = "parakeet-ultra") }
        val id = insertCall()
        calls.update(call(id).copy(localOnly = true))
        processor.run(id)
        assertEquals(StepStatus.DONE, call(id).transcriptStatus)
        assertTrue(summarized.isEmpty())
        assertEquals(StepStatus.NONE, call(id).summaryStatus)
    }

    @Test
    fun directRecordingIsTranscribedBySidesLocally() = runTest {
        useLocal()
        val id = insertCall()
        calls.update(call(id).copy(micMode = MicMode.DIRECT))
        sides("me", "other")
        answer = { listOf(TranscribedPhrase(null, 0, 500, it.name)) }
        assertEquals(Outcome.DONE, processor.run(id))
        assertEquals(2, sentLocally.size)
        assertEquals(setOf(true, false), texts(id).map { it.first }.toSet())
    }

    /** Přepis v telefonu čeká na nabíječku, jen když to nastavení chce; ruční pokus nečeká nikdy. */
    @Test
    fun onlyChosenInPhoneTranscriptsWaitForCharger() = runTest {
        useLocal()
        val waits = insertCall()
        processor.request(waits)
        azure.update { it.copy(inPhoneWhenCharging = false) }
        val now = insertCall()
        processor.request(now)
        azure.update { AzureSettings(localModel = "parakeet-ultra") }
        val trial = insertCall()
        processor.requestInPhone(trial)
        assertEquals(listOf(waits, now, trial), queuedLocally)
        assertEquals(listOf(waits), queuedForCharger)
        assertEquals(listOf(trial), trials)
    }

    /**
     * Hovory čekající na nabíječku po přepnutí na Azure nezůstanou viset ve frontě telefonu: přeřadí se do fronty
     * zvolené služby (tatáž úloha hovoru, takže tu starou nahradí).
     */
    @Test
    fun queuedCallsFollowServiceSwitch() = runTest {
        useLocal()
        val id = insertCall()
        processor.request(id)
        azure.update { it.copy(transcriptService = TranscriptService.AZURE, endpoint = "https://a.cognitiveservices.azure.com", key = "klic") }
        processor.reroute()
        assertEquals(listOf(id to true), enqueued)
    }

    /** Čekající přepis v telefonu se po vypnutí volby „jen při nabíjení“ zařadí znovu, už bez čekání. */
    @Test
    fun queuedCallsFollowChargingSwitch() = runTest {
        useLocal()
        val id = insertCall()
        processor.request(id)
        azure.update { it.copy(inPhoneWhenCharging = false) }
        processor.reroute()
        assertEquals(listOf(id, id), queuedLocally)
        assertEquals(listOf(id), queuedForCharger)
    }

    /** Hovor čekající na paměť se po uvolnění hranice zkusí hned, ne až za několik hodin. */
    @Test
    fun memoryLimitChangeReroutes() {
        val settings = AzureSettings(transcriptService = TranscriptService.LOCAL)
        assertNotEquals(processor.route(settings), processor.route(settings.copy(keepFreeMb = 500)))
    }

    /** Soukromý hovor poslaný k přepisu v telefonu tím není schválený k odeslání; po přepnutí na Azure nikam neodejde. */
    @Test
    fun inPhoneRequestDoesNotApproveSending() = runTest {
        useLocal()
        val id = insertCall()
        calls.update(call(id).copy(localOnly = true))
        processor.request(id)
        assertFalse(call(id).sendApproved)
        azure.update { it.copy(transcriptService = TranscriptService.AZURE, endpoint = "https://a.cognitiveservices.azure.com", key = "klic") }
        processor.reroute()
        processor.run(id)
        assertTrue(sentFiles.isEmpty() && sentToGemini.isEmpty())
    }

    /** Doplnění chybějících přepisů soukromé hovory neschvaluje, ani když jde do služby. */
    @Test
    fun fillingMissingApprovesNothing() = runTest {
        val id = insertCall()
        calls.update(call(id).copy(localOnly = true))
        transcripts.setStatus(id, StepStatus.NONE, null)
        processor.requestMissing()
        assertFalse(call(id).sendApproved)
    }

    /** Přepnutí na službu, která ještě nejde (model nestažený), čekající hovory nezkazí: zůstanou, kde jsou. */
    @Test
    fun rerouteWaitsForUsableService() = runTest {
        val id = insertCall()
        processor.request(id)
        modelReady = false
        useLocal()
        processor.reroute()
        assertEquals(listOf(id to true), enqueued)
        assertTrue(queuedLocally.isEmpty())
        assertEquals(StepStatus.QUEUED, call(id).transcriptStatus)
    }

    /** Přeřazený hovor nenese chybu staré fronty („málo paměti, zkusím to znovu“). */
    @Test
    fun rerouteClearsOldError() = runTest {
        useLocal()
        val id = insertCall()
        processor.request(id)
        transcripts.setStatus(id, StepStatus.QUEUED, "Volné paměti je 1,0 GB")
        azure.update { it.copy(transcriptService = TranscriptService.AZURE, endpoint = "https://a.cognitiveservices.azure.com", key = "klic") }
        processor.reroute()
        assertNull(call(id).transcriptError)
    }

    /**
     * Zrušený přepis v telefonu dobíhá rozpracovaný úsek modelu; nový běh téhož hovoru na něj počká a nepovažuje
     * ho za spadlý.
     */
    @Test
    fun cancelledRunIsNotMistakenForCrash() = kotlinx.coroutines.runBlocking {
        useLocal()
        val id = insertCall()
        transcripts.setStatus(id, StepStatus.QUEUED, null)
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        var first = true
        answer = {
            if (first) { first = false; withContext(kotlinx.coroutines.NonCancellable) { release.await() } }
            listOf(TranscribedPhrase(null, 0, 500, "Dobrý den."))
        }
        val old = launch(kotlinx.coroutines.Dispatchers.Default) { processor.run(id) }
        while (call(id).transcriptStatus != StepStatus.RUNNING) kotlinx.coroutines.delay(10)
        old.cancel()
        val again = launch(kotlinx.coroutines.Dispatchers.Default) { processor.run(id) }
        kotlinx.coroutines.delay(200)
        release.complete(Unit)
        old.join(); again.join()
        assertEquals(StepStatus.DONE, call(id).transcriptStatus)
        assertTrue(failures.isEmpty())
    }

    /** Hovor čekající, až model uvolní jiný hovor, není „rozběhnutý“: pád při tom prvním ho neoznačí jako spadlý. */
    @Test
    fun waitingForModelStaysQueued() = kotlinx.coroutines.runBlocking {
        useLocal()
        val first = insertCall()
        val second = insertCall()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        answer = { release.await(); listOf(TranscribedPhrase(null, 0, 500, "Dobrý den.")) }
        transcripts.setStatus(first, StepStatus.QUEUED, null)
        transcripts.setStatus(second, StepStatus.QUEUED, null)
        val a = launch(kotlinx.coroutines.Dispatchers.Default) { processor.run(first) }
        while (call(first).transcriptStatus != StepStatus.RUNNING) kotlinx.coroutines.delay(10)
        // Čekající úloha hned skončí: nedrží telefon vzhůru a odpojení nabíječky jí neubere pokus.
        assertEquals(Outcome.DONE, processor.run(second))
        assertEquals(StepStatus.QUEUED, call(second).transcriptStatus)
        assertTrue(queuedLocally.isEmpty())
        release.complete(Unit)
        a.join()
        assertEquals("další pustí ten dokončený", listOf(second), queuedLocally)
        processor.run(second)
        assertEquals(StepStatus.DONE, call(second).transcriptStatus)
        assertEquals(listOf(second), queuedLocally)
    }

    /** Pokusné tlačítko: hovor se přepíše v telefonu, i když jinak přepisuje Azure. */
    @Test
    fun oneCallCanBeTranscribedInPhone() = runTest {
        azure.update { it.copy(localModel = "parakeet-ultra") }
        val id = insertCall()
        processor.requestInPhone(id)
        assertEquals(listOf(id), queuedLocally)
        assertTrue(enqueued.isEmpty())
        assertEquals(Outcome.DONE, processor.inPhone.run(id))
        assertEquals(listOf("a.m4a"), sentLocally)
        assertTrue(sentFiles.isEmpty() && sentToGemini.isEmpty())
        assertTrue("původní zvuk zůstane pro Azure", File(tmp.root, "a.flac").exists())
        assertEquals(File(tmp.root, "a.flac").path, call(id).originalPath)
    }

    /** Kdo přepis mezitím vypnul, nechce ho ani u hovorů, které už ve frontě čekají. */
    @Test
    fun callWaitingInPhoneIsNotTranscribedAfterTurningOff() = runTest {
        useLocal()
        val id = insertCall()
        processor.request(id)
        azure.update { it.copy(transcriptService = TranscriptService.NONE) }
        assertEquals(Outcome.DONE, processor.inPhone.run(id))
        assertTrue(sentLocally.isEmpty())
        assertEquals(StepStatus.NONE, call(id).transcriptStatus)
    }

    /** Přepis v telefonu není souhlas s tím, aby soukromý hovor odešel ke shrnutí. */
    @Test
    fun transcribingPrivateCallInPhoneDoesNotApproveSending() = runTest {
        azure.update { it.copy(localModel = "parakeet-ultra") }
        val id = insertCall()
        calls.update(call(id).copy(localOnly = true))
        processor.requestInPhone(id)
        assertEquals(Outcome.DONE, processor.inPhone.run(id))
        assertEquals(StepStatus.DONE, call(id).transcriptStatus)
        assertFalse(call(id).sendApproved)
    }

    /** Málo paměti není vadná strana hovoru; přepisovat místo ní celou nahrávku by paměť jen dál ubíralo. */
    @Test
    fun lowMemoryStopsDirectRecordingRightAway() = runTest {
        useLocal()
        val id = insertCall()
        calls.update(call(id).copy(micMode = MicMode.DIRECT))
        sides("me", "other")
        answer = { throw ServiceException.Temporary("Málo paměti") }
        assertEquals(Outcome.RETRY, processor.run(id))
        assertFalse("a.m4a" in sentLocally)
        assertEquals(StepStatus.QUEUED, call(id).transcriptStatus)
    }

    /** Otevření aplikace uprostřed přepisu v telefonu nesmí nahrávku poslat i do Azure. */
    @Test
    fun recoveryLeavesCallWaitingInPhone() = runTest {
        val waiting = insertCall()
        val lost = insertCall()
        processor.requestInPhone(waiting)
        transcripts.setStatus(lost, StepStatus.QUEUED, null)
        processor.recover()
        assertEquals(listOf(lost to false), enqueued)
    }

    /** Bez Azure shrnutí udělat nejde; pokus o něj by hotový přepis ukázal jako nepovedený. */
    @Test
    fun trialWithoutAzureDoesNotAskForSummary() = runTest {
        azure.update { AzureSettings(localModel = "parakeet-ultra") }
        val id = insertCall()
        processor.inPhone.run(id)
        assertEquals(StepStatus.DONE, call(id).transcriptStatus)
        assertEquals(StepStatus.NONE, call(id).summaryStatus)
        assertTrue(summarized.isEmpty())
    }

    /** Model, který zná časy slov, přepíše společnou nahrávku; slova si strany rozdělí podle hlasitosti. */
    @Test
    fun directRecordingIsTranscribedTogetherWhenModelTimesWords() = runTest {
        useLocal()
        val id = insertCall()
        calls.update(call(id).copy(micMode = MicMode.DIRECT))
        sides("me", "other")
        val (me, other) = listOf<Byte>(-20, -80) to listOf<Byte>(-80, -20)
        File(tmp.root, "a.lev").writeBytes(byteArrayOf(2) + List(10) { me }.flatten() + List(10) { other }.flatten())
        answer = { listOf(TranscribedPhrase(null, 0, 2_000, "Ahoj. Nazdar.", listOf(SpokenWord(100, 500, "Ahoj."), SpokenWord(1_200, 1_600, "Nazdar.")))) }
        assertEquals(Outcome.DONE, processor.run(id))
        assertEquals(listOf("a.m4a"), sentLocally)
        assertEquals(listOf(true to "Ahoj.", false to "Nazdar."), texts(id))
    }

    /** Hovor z mikrofonů u ucha: mluvčí jsou poznat i bez oddělených stop. */
    @Test
    fun microphoneRecordingGetsSpeakersFromLoudness() = runTest {
        useLocal()
        val id = insertCall()
        val (me, other) = listOf<Byte>(-45, -50) to listOf<Byte>(-64, -51)
        val silence = List(20) { listOf<Byte>(-82, -80) }.flatten()
        File(tmp.root, "a.lev").writeBytes(byteArrayOf(2) + List(40) { me }.flatten() + List(40) { other }.flatten() + silence)
        answer = { listOf(TranscribedPhrase(null, 0, 8_000, "Ahoj. Nazdar.", listOf(SpokenWord(100, 500, "Ahoj."), SpokenWord(5_000, 5_400, "Nazdar.")))) }
        assertEquals(Outcome.DONE, processor.run(id))
        assertEquals(listOf(true to "Ahoj.", false to "Nazdar."), texts(id))
        assertTrue(speakersKnown(transcripts.getPhrases(id), call(id).micMode))
    }

    /** Souhlas s odesláním textu ke shrnutí nedovoluje poslat zvuk, a souhlas pro Azure neplatí pro Google. */
    @Test
    fun audioNeedsItsOwnApprovalForEachService() = runTest {
        val id = insertCall()
        calls.update(call(id).copy(localOnly = true, durationSec = 60))
        transcripts.approveText(id, SummaryService.AZURE)
        processor.request(id)
        processor.run(id)
        assertTrue("text není zvuk", sentFiles.isEmpty() && enqueued.isEmpty())
        processor.request(id, approve = true)
        assertEquals(TranscriptService.AZURE, call(id).audioTo)
        azure.update { it.copy(transcriptService = TranscriptService.GEMINI, geminiKey = "g") }
        processor.run(id)
        assertTrue("Google souhlas nemá", sentFiles.isEmpty())
        assertEquals(StepStatus.NONE, call(id).transcriptStatus)
        azure.update { it.copy(transcriptService = TranscriptService.AZURE) }
        processor.run(id)
        assertEquals(listOf("a.m4a"), sentFiles)
    }

    /** Hovory čekají, až na ně přijde řada; vzdaný hovor nesmí ostatní nechat stát, dočasná chyba je nemá budit. */
    @Test
    fun givenUpCallLetsTheNextOneGo() = runTest {
        useLocal()
        val first = insertCall()
        val second = insertCall()
        transcripts.setStatus(first, StepStatus.QUEUED, null)
        transcripts.setStatus(second, StepStatus.QUEUED, null)
        answer = { throw ServiceException.Temporary("Málo paměti") }
        assertEquals(Outcome.RETRY, processor.run(first))
        assertTrue(queuedLocally.isEmpty())
        processor.giveUp(first)
        assertEquals(listOf(second), queuedLocally)
    }

    /** „Zkusit znovu“ v seznamu není souhlas: soukromý hovor zůstane, jak je, a nic se nenaplánuje. */
    @Test
    fun plainRequestLeavesPrivateCallAlone() = runTest {
        val id = insertCall()
        calls.update(call(id).copy(localOnly = true))
        transcripts.setStatus(id, StepStatus.FAILED, null)
        processor.request(id)
        assertEquals(StepStatus.FAILED, call(id).transcriptStatus)
        assertFalse(call(id).sendApproved)
        assertTrue(enqueued.isEmpty())
        processor.request(id, approve = true)
        assertTrue(call(id).sendApproved)
        assertEquals(listOf(id to true), enqueued)
    }

    /** Dotaz při shrnutí v telefonu mluví jen o zvuku; pozdější přepnutí na službu textem neprojde bez dalšího dotazu. */
    @Test
    fun audioApprovalCoversTextOnlyWhenServiceSummarizes() = runTest {
        val id = insertCall()
        calls.update(call(id).copy(localOnly = true))
        azure.update { it.copy(summaryService = SummaryService.LOCAL) }
        processor.request(id, approve = true)
        assertEquals(TranscriptService.AZURE to false, call(id).audioTo to call(id).sendApproved)
        azure.update { it.copy(summaryService = SummaryService.OPENAI, openAiKey = "sk") }
        processor.request(id, approve = true)
        assertEquals("odeslání zvuku už schválené je, o textu dotaz nebyl", false, call(id).mayRead(SummaryService.OPENAI))
    }

    /** Výpadek u jedné strany nesmí znovu platit za druhou, která už přepsaná je. */
    @Test
    fun retrySendsOnlyTheMissingSide() = runTest {
        val id = insertCall()
        calls.update(call(id).copy(micMode = MicMode.DIRECT))
        sides("me", "other")
        var broken = true
        answer = { audio ->
            if (audio.name == "a.other.m4a" && broken) throw ServiceException.Temporary("Výpadek")
            listOf(TranscribedPhrase(null, 0, 500, audio.name))
        }
        assertEquals(Outcome.RETRY, processor.run(id))
        broken = false
        assertEquals(Outcome.DONE, processor.run(id))
        assertEquals(1, sentFiles.count { it == "a.me.m4a" })
        assertEquals(2, sentFiles.count { it == "a.other.m4a" })
        // Ruční nový přepis už zase platí za obě.
        again(id)
        assertEquals(2, sentFiles.count { it == "a.me.m4a" })
    }

    @Test
    fun userNameHelpsTheTranscript() = runTest {
        azure.update { it.copy(userName = "Jan Hnízdil") }
        processor.run(insertCall())
        assertEquals(listOf("Jan Novák", "Jan Hnízdil", "Contoso"), sentPhrases)
    }

    /** Hromadné doplnění nesmí spustit stovky úloh najednou; průběžně posouvá další z fronty. */
    @Test
    fun requestMissingBoundsInitialJobsAndDrainsQueue() = runTest {
        val ids = (1..8).map { insertCall() }
        assertEquals(8, processor.requestMissing())
        assertTrue(ids.all { call(it).transcriptStatus == StepStatus.QUEUED })
        assertEquals(TranscriptionProcessor.MAX_ACTIVE_CLOUD, enqueued.size)
        val processed = mutableSetOf<Long>()
        while (true) {
            val next = enqueued.map { it.first }.firstOrNull { it !in processed } ?: break
            processed += next
            assertEquals(Outcome.DONE, processor.run(next))
        }
        assertEquals(ids.toSet(), processed)

        // Lokální přepis v telefonu spouští nejvýš jeden hovor naráz.
        useLocal()
        queuedLocally.clear()
        val localIds = (1..4).map { insertCall() }
        assertEquals(4, processor.requestMissing())
        assertEquals(TranscriptionProcessor.MAX_ACTIVE_LOCAL, queuedLocally.size)
        assertEquals(localIds.first(), queuedLocally.single())
    }

    /** H2: Vyčerpání pokusů prvního hovoru nesmí zaseknout zbytek cloudové dávky. */
    @Test
    fun retryExhaustionDrainsRemainingCloudBatch() = runTest {
        val cloudIds = (1..5).map { insertCall() }
        assertEquals(5, processor.requestMissing())
        val first = enqueued.first().first
        answer = { throw ServiceException.Temporary("429") }
        assertEquals(Outcome.RETRY, processor.run(first))
        processor.giveUp(first)
        assertEquals(StepStatus.FAILED, call(first).transcriptStatus)
        assertTrue(
            "giveUp() musí posunout další hovor z fronty",
            enqueued.map { it.first }.toSet().size > TranscriptionProcessor.MAX_ACTIVE_CLOUD,
        )
        answer = { listOf(TranscribedPhrase(null, 0, 500, "ok")) }
        val processed = mutableSetOf(first)
        while (true) {
            val next = enqueued.map { it.first }.firstOrNull { it !in processed } ?: break
            processed += next
            assertEquals(Outcome.DONE, processor.run(next))
        }
        assertEquals(cloudIds.toSet(), processed)
    }

    /** H2: Vyčerpání pokusů v lokální dávce (MAX_ACTIVE_LOCAL = 1) nesmí zaseknout další hovory. */
    @Test
    fun retryExhaustionDrainsRemainingLocalBatch() = runTest {
        useLocal()
        val localIds = (1..3).map { insertCall() }
        assertEquals(3, processor.requestMissing())
        assertEquals(listOf(localIds[0]), queuedLocally)
        answer = { throw ServiceException.Temporary("chyba modelu") }
        assertEquals(Outcome.RETRY, processor.run(localIds[0]))
        processor.giveUp(localIds[0])
        assertEquals(StepStatus.FAILED, call(localIds[0]).transcriptStatus)
        assertTrue("lokální dávka se nezasekne", localIds[1] in queuedLocally)
        answer = { listOf(TranscribedPhrase(null, 0, 500, "lokální ok")) }
        val processed = mutableSetOf(localIds[0])
        while (true) {
            val next = queuedLocally.firstOrNull { it !in processed } ?: break
            processed += next
            assertEquals(Outcome.DONE, processor.run(next))
        }
        assertEquals(localIds.toSet(), processed)
    }

    /** H4: Hromadný ani ruční lokální přepis nesmí udělit sendApproved=1 soukromému hovoru pro cloudové shrnutí. */
    @Test
    fun batchLocalTranscriptionDoesNotApprovePrivateCallForCloudSummary() = runTest {
        useLocal()
        azure.update { it.copy(endpoint = "https://a.cognitiveservices.azure.com", key = "klic") }
        val id = insertCall()
        calls.update(call(id).copy(localOnly = true))
        assertEquals(1, processor.requestMissing())
        assertFalse("lokální dávka nesmí nastavit sendApproved", call(id).sendApproved)
        assertEquals(Outcome.DONE, processor.run(id))
        assertFalse("po lokálním přepisu zůstává soukromý", call(id).sendApproved)

        var cloudCalled = false
        val summaryProcessor = SummaryProcessor(
            calls, transcripts, db.summaryDao(), azure,
            summarizer = { _, _ -> cloudCalled = true; error("nesmí se zavolat") },
            scheduler = { _, _ -> },
            notifier = object : SummaryNotifier {
                override fun showSummaryReady(call: CallEntity, title: String, myTasks: Int, contact: ContactDetails?) = Unit
                override fun showSummaryFailed(callId: Long, message: String) = Unit
                override fun clear(callId: Long) = Unit
            },
        )
        assertEquals(Outcome.DONE, summaryProcessor.run(id))
        assertFalse("soukromý hovor nesmí odejít do cloudového Azure shrnutí", cloudCalled)
        assertEquals(StepStatus.NONE, call(id).summaryStatus)
    }
}
