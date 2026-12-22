package cz.hnizdil.callrecorder.recording

import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.CallStorage
import cz.hnizdil.callrecorder.data.alsoCalled
import cz.hnizdil.callrecorder.direct.DirectAudio
import cz.hnizdil.callrecorder.direct.DirectOnlyCapture
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.MicMode
import cz.hnizdil.callrecorder.settings.RecordingSettings
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private const val IDLE = 0
private const val RINGING = 1
private const val OFFHOOK = 2

class CallSessionControllerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val events = mutableListOf<String>()
    private val dao = FakeCallDao()
    private val capture = FakeCapture(events)
    private val speaker = FakeSpeaker()
    private val notifier = FakeNotifier(events)
    private val finalizer = FakeFinalizer()
    private val inCallAudio = FakeInCallAudio()
    private var now = 1_000L

    private var caller: CallerSource? = null
    private class FakeCaller(var may: Boolean = true) : CallerSource {
        var endedCount = 0
        override suspend fun identify() = Caller("+420777", "Jan")
        override suspend fun mayRecord() = may
        override fun ended() { endedCount++ }
    }

    private fun controller(settings: RecordingSettings = RecordingSettings()) =
        FakeSettingsStore(settings).let { store ->
            store to CallSessionController(
                store, dao, CallStorage(tmp.root), capture, speaker, notifier, finalizer,
                inCallAudio, CoroutineScope(Dispatchers.Unconfined), caller, clock = { now },
            )
        }

    @Test
    fun offhookThenIdle_createsFinalizingRowAndEnqueues() = runTest {
        val (_, c) = controller()
        c.onCallState(OFFHOOK)
        now = 61_000L
        c.onCallState(IDLE)
        val row = dao.rows.values.single()
        assertEquals(CallStatus.FINALIZING, row.status)
        assertEquals(1_000L, row.startedAt)
        assertEquals(61_000L, row.endedAt)
        assertEquals(60, row.durationSec)
        assertEquals("-40,-35", row.levelsCsv)
        assertEquals(listOf(row.id), finalizer.enqueued)
        assertEquals(listOf("notifier.showRecording", "capture.start", "capture.stop"), events)
        assertEquals(1, notifier.hideCount)
        assertNull(c.currentCallId)
    }

    @Test
    fun secondOffhookWhileRecording_isIgnored() = runTest {
        val (_, c) = controller()
        c.onCallState(OFFHOOK); c.onCallState(OFFHOOK); c.onCallState(IDLE)
        assertEquals(1, dao.rows.size)
        assertEquals(1, capture.startCount)
    }

    @Test
    fun ringingThenIdle_createsNothing() = runTest {
        val (_, c) = controller()
        c.onCallState(RINGING); c.onCallState(IDLE)
        assertTrue(dao.rows.isEmpty())
        assertTrue(tmp.root.listFiles().isNullOrEmpty())
        assertTrue(finalizer.enqueued.isEmpty())
    }

    @Test
    fun disabled_createsNothing() = runTest {
        val (_, c) = controller(RecordingSettings(enabled = false))
        c.onCallState(OFFHOOK); c.onCallState(IDLE)
        assertTrue(dao.rows.isEmpty())
        assertEquals(0, capture.startCount)
    }

    @Test
    fun captureFails_marksFailedAndNotifies() = runTest {
        capture.failWith = CaptureException("Mikrofon se nepodařilo spustit")
        val (_, c) = controller()
        c.onCallState(OFFHOOK)
        val row = dao.rows.values.single()
        assertEquals(CallStatus.FAILED, row.status)
        assertEquals("Mikrofon se nepodařilo spustit", row.errorMessage)
        assertEquals(listOf("Mikrofon se nepodařilo spustit"), notifier.failures)
        assertEquals(1, notifier.hideCount)
        assertNull(c.currentCallId)
        assertTrue(tmp.root.listFiles().isNullOrEmpty())
        c.onCallState(IDLE)
        assertTrue(finalizer.enqueued.isEmpty())
    }

    @Test
    fun speakerMethod_appliedAndStored() = runTest {
        val (_, c) = controller(RecordingSettings(speakerMethod = SpeakerMethod.DIALER_CLICK))
        c.onCallState(OFFHOOK)
        assertTrue(dao.rows.values.single().speakerApplied)
        assertEquals(listOf(SpeakerMethod.DIALER_CLICK), speaker.applied)
        c.onCallState(IDLE)
        assertEquals(1, inCallAudio.stopCount)
    }

    @Test
    fun storesReallyUsedMicrophones() = runTest {
        val (_, c) = controller()
        c.onCallState(OFFHOOK); c.onCallState(IDLE)
        capture.usedMode = MicMode.DEFAULT
        c.onCallState(OFFHOOK); c.onCallState(IDLE)
        assertEquals(listOf(MicMode.STEREO, MicMode.DEFAULT), dao.rows.values.map { it.micMode })
        assertTrue(dao.rows.values.all { it.audioSource == AudioSourceOption.VOICE_RECOGNITION })
        assertEquals("vstup bottom", dao.rows.values.first().micDetail)
    }

    @Test
    fun callAudioFailure_doesNotStopRecording() = runTest {
        inCallAudio.failWith = IllegalStateException("audio")
        val (_, c) = controller()
        c.onCallState(OFFHOOK)
        assertTrue(capture.isActive)
        c.onCallState(IDLE)
        assertEquals(CallStatus.FINALIZING, dao.rows.values.single().status)
        assertTrue(notifier.failures.isEmpty())
    }

    @Test
    fun recoverOrphans_restoresVolumeLeftByKilledApp() = runTest {
        val (_, c) = controller()
        c.recoverOrphans()
        assertEquals(1, inCallAudio.restoreCount)
    }

    @Test
    fun headset_warnsAndMarksOnlyThatCall() = runTest {
        val (_, c) = controller()
        c.onCallState(OFFHOOK)
        inCallAudio.onHeadset()
        c.onCallState(IDLE)
        c.onCallState(OFFHOOK); c.onCallState(IDLE)
        assertEquals(listOf(true, false), dao.rows.values.map { it.headsetWarning })
        assertEquals(1, notifier.headsetCount)
    }

    @Test
    fun volumeSettingIsPassedOnAndAudioStopsAlsoAfterDiscard() = runTest {
        val (_, c) = controller(RecordingSettings(maxCallVolume = false))
        c.onCallState(OFFHOOK)
        assertEquals(false, inCallAudio.raise)
        c.discardCurrent()
        assertEquals(1, inCallAudio.stopCount)
    }

    @Test
    fun speakerOff_isNotApplied() = runTest {
        val (_, c) = controller()
        c.onCallState(OFFHOOK)
        assertTrue(speaker.applied.isEmpty())
        assertFalse(dao.rows.values.single().speakerApplied)
    }

    @Test
    fun discard_removesRowAndFiles() = runTest {
        val (_, c) = controller()
        c.onCallState(OFFHOOK)
        val wav = File(dao.rows.values.single().wavPath!!)
        c.discardCurrent()
        assertTrue(dao.rows.isEmpty())
        assertFalse(wav.exists())
        assertEquals(1, notifier.hideCount)
        assertNull(c.currentCallId)
        c.onCallState(IDLE)
        assertTrue(finalizer.enqueued.isEmpty())
    }

    @Test
    fun captureStartThrowsUnexpected_marksFailed() = runTest {
        capture.failWith = IllegalStateException("storage")
        val (_, c) = controller()
        c.onCallState(OFFHOOK)
        val row = dao.rows.values.single()
        assertEquals(CallStatus.FAILED, row.status)
        assertEquals(1, notifier.failures.size)
        assertEquals(1, notifier.hideCount)
        assertNull(c.currentCallId)
    }

    @Test
    fun captureEndedEarly_storesWarningAndNotifies() = runTest {
        capture.error = "mikrofon odpojen"
        val (_, c) = controller()
        c.onCallState(OFFHOOK); c.onCallState(IDLE)
        val row = dao.rows.values.single()
        assertEquals(CallStatus.FINALIZING, row.status)
        assertEquals("Nahrávání se přerušilo: mikrofon odpojen", row.errorMessage)
        assertEquals(listOf("Nahrávání se přerušilo: mikrofon odpojen"), notifier.failures)
        assertEquals(listOf(row.id), finalizer.enqueued)
    }

    @Test
    fun unexpectedErrorWhileStopping_doesNotThrowAndCleansUp() = runTest {
        val (_, c) = controller()
        c.onCallState(OFFHOOK)
        dao.failUpdates = true
        c.onCallState(IDLE)
        assertEquals(1, notifier.hideCount)
        assertEquals(1, notifier.failures.size)
        assertNull(c.currentCallId)
        assertEquals(false, capture.isActive)
    }

    @Test
    fun recoverOrphans_enqueuesStaleRows() = runTest {
        fun row(status: CallStatus) = CallEntity(
            startedAt = 1, audioSource = AudioSourceOption.MIC, speakerMethod = SpeakerMethod.OFF, status = status,
        )
        val a = dao.insert(row(CallStatus.RECORDING))
        val b = dao.insert(row(CallStatus.FINALIZING))
        dao.insert(row(CallStatus.RECORDED))
        val (_, c) = controller()
        c.recoverOrphans()
        assertEquals(setOf(a, b), finalizer.enqueued.toSet())
    }

    /** Hledání tlačítka reproduktoru trvá až 10 s; konec hovoru ani zahození na něj nesmí čekat. */
    @Test
    fun searchingForSpeakerButtonDoesNotBlockTheCall() = runTest {
        var cancelled = 0
        speaker.onApply = { try { awaitCancellation() } finally { cancelled++ } }
        val (_, c) = controller(RecordingSettings(speakerMethod = SpeakerMethod.DIALER_CLICK))
        withTimeout(1_000) { c.onCallState(OFFHOOK); c.onCallState(IDLE) }
        assertEquals(CallStatus.FINALIZING, dao.rows.values.single().status)
        withTimeout(1_000) { c.onCallState(OFFHOOK); c.discardCurrent() }
        assertEquals(1, dao.rows.size)
        assertEquals(2, cancelled)
    }

    /** Bez zvuku není co zkoušet znovu. */
    @Test
    fun failedStartLeavesNoRecordingToRetry() = runTest {
        capture.failWith = CaptureException("Mikrofon se nepodařilo spustit")
        val (_, c) = controller()
        c.onCallState(OFFHOOK)
        assertNull(dao.rows.values.single().wavPath)
    }

    /** S přímým záznamem není potřeba zesilovat ani přepínat hovor a sluchátka nevadí. */
    @Test
    fun directRecordingLeavesTheCallAlone() = runTest {
        capture.usedMode = MicMode.DIRECT; capture.direct = true
        val (_, c) = controller(RecordingSettings(speakerMethod = SpeakerMethod.DIALER_CLICK))
        c.onCallState(OFFHOOK)
        inCallAudio.onHeadset()
        c.onCallState(IDLE)
        assertEquals(false, inCallAudio.raise)
        assertTrue(speaker.applied.isEmpty())
        assertEquals(0, notifier.headsetCount)
        val row = dao.rows.values.single()
        assertEquals(MicMode.DIRECT to false, row.micMode to row.headsetWarning)
    }

    /** Bez mikrofonu je přímý záznam rovnou v hlavní nahrávce; po pádu se nesmí vydávat za dva mikrofony. */
    @Test
    fun directOnlyCallIsMarkedRightAwayAndCanBeDiscarded() = runTest {
        val direct = object : DirectAudio {
            override fun start(file: File) = true.also { file.writeBytes(ByteArray(44)) }
            override fun stop() = null
        }
        val c = CallSessionController(
            FakeSettingsStore(RecordingSettings()), dao, CallStorage(tmp.root), DirectOnlyCapture(direct), speaker, notifier, finalizer,
            inCallAudio, CoroutineScope(Dispatchers.Unconfined), null, clock = { now },
        )
        c.onCallState(OFFHOOK)
        assertEquals(MicMode.DIRECT, dao.rows.values.single().micMode)
        c.discardCurrent()
        c.onCallState(OFFHOOK)
        assertTrue(dao.rows.isEmpty())
        assertTrue(tmp.root.walk().none { it.extension == "wav" })
    }

    @Test
    fun unusableDirectRecordingIsMarkedAsMicrophone() = runTest {
        capture.usedMode = MicMode.DIRECT; capture.direct = false
        val (_, c) = controller()
        c.onCallState(OFFHOOK); inCallAudio.onHeadset(); c.onCallState(IDLE)
        val row = dao.rows.values.single()
        assertEquals(MicMode.STEREO to true, row.micMode to row.headsetWarning)
    }

    /** Když běží přímý záznam, mikrofon nahrává zálohu jen jedním mikrofonem; hovor to nesmí tvrdit jinak. */
    @Test
    fun monoBackupIsMarkedAsOneMicrophone() = runTest {
        capture.usedMode = MicMode.DIRECT; capture.direct = false; capture.fallbackMode = MicMode.DEFAULT
        val (_, c) = controller()
        c.onCallState(OFFHOOK); c.onCallState(IDLE)
        assertEquals(MicMode.DEFAULT, dao.rows.values.single().micMode)
    }

    @Test
    fun privateContactLeavesNoTrace() = runTest {
        val who = FakeCaller(may = false).also { caller = it }
        val (_, c) = controller()
        c.onCallState(OFFHOOK); c.onCallState(IDLE)
        assertTrue(dao.rows.isEmpty())
        assertTrue(events.isEmpty())
        assertEquals(1, who.endedCount)
    }

    @Test
    fun nameIsKnownDuringTheCall() = runTest {
        caller = FakeCaller()
        val (_, c) = controller()
        c.onCallState(OFFHOOK)
        assertEquals("Jan", dao.rows.values.single().contactName)
        assertEquals(CallStatus.RECORDING, dao.rows.values.single().status)
        c.onCallState(IDLE)
        assertEquals("+420777", dao.rows.values.single().phoneNumber)
    }

    /** Odmítnutý čekající hovor vypadá jako nový začátek; soukromý ani zahozený hovor se tím nesmí začít nahrávat. */
    @Test
    fun waitingCallDoesNotStartDeclinedRecording() = runTest {
        val who = FakeCaller(may = false).also { caller = it }
        val (_, c) = controller()
        c.onCallState(OFFHOOK)
        who.may = true
        c.onCallState(RINGING); c.onCallState(OFFHOOK)
        assertEquals(0, capture.startCount)
        val (_, d) = controller()
        d.onCallState(OFFHOOK); d.discardCurrent()
        d.onCallState(RINGING); d.onCallState(OFFHOOK)
        assertEquals(1, capture.startCount)
        d.onCallState(IDLE); d.onCallState(OFFHOOK)
        assertEquals("další hovor už ano", 2, capture.startCount)
    }

    private val teams = AppCall("com.microsoft.teams", "Porada týmu")

    /** Hovor z Teams: Android ho ohlásí bez čísla, aplikaci a jméno prozradí až upozornění během hovoru. */
    @Test
    fun appCallDuringRecordingNamesTheCall() = runTest {
        val (_, c) = controller()
        c.onCallState(OFFHOOK)
        c.onAppCall(teams)
        val row = dao.rows.values.single()
        assertEquals("com.microsoft.teams", row.app)
        assertEquals("Porada týmu", row.contactName)
        c.onAppCall(AppCall("com.microsoft.teams", null))
        assertEquals("upozornění beze jména jméno nesmaže", "Porada týmu", dao.rows.values.single().contactName)
    }

    /** Upozornění při vyzvánění přijde dřív než hovor; staré patří jinému hovoru. */
    @Test
    fun appCallBeforeRecordingIsUsedOnlyWhenFresh() = runTest {
        val (_, c) = controller()
        c.onAppCall(teams)
        now = 30_000L
        c.onCallState(OFFHOOK)
        assertEquals("com.microsoft.teams", dao.rows.values.single().app)
        c.onCallState(IDLE)
        c.onAppCall(teams)
        now = 500_000L
        c.onCallState(OFFHOOK)
        assertNull(dao.rows.values.last().app)
    }

    /** Během schůzky zazvoní WhatsApp: jméno se přepíše, ale kdo byl v hovoru před tím, se nesmí ztratit. */
    @Test
    fun anotherAppCallKeepsTheFirstCaller() = runTest {
        val (_, c) = controller()
        c.onCallState(OFFHOOK)
        c.onAppCall(teams.copy(ongoing = true))
        assertNull("jeden volající", dao.rows.values.single().otherCallers)
        c.onAppCall(AppCall("com.whatsapp", "Eva"))
        assertEquals("Porada týmu", dao.rows.values.single().otherCallers)
        c.onAppCall(teams)
        assertEquals("Porada týmu\nEva", dao.rows.values.single().otherCallers)
    }

    /** Jméno doplněné k témuž hovoru není další volající. */
    @Test
    fun lateNameIsNotAnotherCaller() = runTest {
        val (_, c) = controller()
        c.onCallState(OFFHOOK)
        c.onAppCall(AppCall("com.microsoft.teams", null, ongoing = true))
        c.onAppCall(teams.copy(ongoing = true))
        assertNull(dao.rows.values.single().otherCallers)
        c.onAppCall(AppCall("com.whatsapp", null, ongoing = true))
        c.onAppCall(AppCall("com.whatsapp", "Eva", ongoing = true))
        assertEquals("Porada týmu", dao.rows.values.single().otherCallers)
    }

    /** Jen zazvonění nedokazuje, s kým hovor byl: jisté je až upozornění hned po zvednutí. */
    @Test
    fun ringAloneDoesNotProveTheCaller() = runTest {
        val (_, c) = controller()
        c.onAppCall(teams)
        c.onCallState(OFFHOOK)
        assertEquals("možná odmítnutý hovor před tímto", listOf(""), dao.rows.values.last().alsoCalled)
        c.onAppCall(teams)
        assertEquals("opakované zvonění", listOf(""), dao.rows.values.last().alsoCalled)
        c.onAppCall(AppCall("com.microsoft.teams", null, ongoing = true))
        assertEquals("probíhá hovor, ale neví se s kým", listOf(""), dao.rows.values.last().alsoCalled)
        c.onAppCall(teams.copy(ongoing = true))
        assertEquals("aplikace hovor potvrdila", emptyList<String>(), dao.rows.values.last().alsoCalled)
        c.onCallState(IDLE)
        c.onCallState(OFFHOOK)
        now += 60_000L
        c.onAppCall(AppCall("com.whatsapp", "Eva", ongoing = true))
        assertEquals("zvonění uprostřed neznámého hovoru", listOf(""), dao.rows.values.last().alsoCalled)
    }

    /** Během běžného hovoru se ozval někdo přes aplikaci: jméno hovoru zůstává, ale ví se o něm. */
    @Test
    fun appCallerDuringPhoneCallIsRemembered() = runTest {
        caller = FakeCaller()
        val (_, c) = controller()
        c.onCallState(OFFHOOK)
        c.onAppCall(AppCall("com.whatsapp", "Eva"))
        val row = dao.rows.values.single()
        assertEquals("Jan", row.contactName)
        assertEquals(listOf("Eva"), row.alsoCalled)
        c.onAppCall(AppCall("com.whatsapp", null))
        assertEquals("zvonění beze jména nic nepřidá", listOf("Eva"), dao.rows.values.single().alsoCalled)
        c.onAppCall(AppCall("com.whatsapp", null, ongoing = true))
        assertEquals("přijatý hovor s někým neznámým", listOf("Eva", ""), dao.rows.values.single().alsoCalled)
    }

    /** Běžný hovor s číslem: upozornění jiné aplikace ho nepřejmenuje. */
    @Test
    fun appCallDoesNotRenamePhoneCall() = runTest {
        caller = FakeCaller()
        val (_, c) = controller()
        c.onCallState(OFFHOOK)
        c.onAppCall(teams)
        val row = dao.rows.values.single()
        assertEquals("+420777", row.phoneNumber)
        assertEquals("Jan", row.contactName)
        assertNull(row.app)
    }
}
