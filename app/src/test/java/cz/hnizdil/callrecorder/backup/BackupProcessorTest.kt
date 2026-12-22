package cz.hnizdil.callrecorder.backup

import cz.hnizdil.callrecorder.i18n.AppLanguage
import cz.hnizdil.callrecorder.i18n.Texts
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cz.hnizdil.callrecorder.data.AppDatabase
import cz.hnizdil.callrecorder.data.BackupCounts
import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.PhraseEntity
import cz.hnizdil.callrecorder.data.StepStatus
import cz.hnizdil.callrecorder.data.SummaryEntity
import cz.hnizdil.callrecorder.data.TaskEntity
import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.processing.Outcome
import cz.hnizdil.callrecorder.processing.ServiceException
import cz.hnizdil.callrecorder.processing.ServiceHttp
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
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

class FakeBackupStore(initial: BackupSettings = BackupSettings()) : BackupSettingsStore {
    private val state = MutableStateFlow(initial)
    override val settings: Flow<BackupSettings> = state
    override suspend fun current() = state.value
    override suspend fun update(transform: (BackupSettings) -> BackupSettings) { state.value = transform(state.value) }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupProcessorTest {
    @get:Rule val tmp = TemporaryFolder()
    private val zone = ZoneId.of("Europe/Prague")
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
        .allowMainThreadQueries().build()
    private val server = MockWebServer()
    private val drive = FakeDrive(server)
    private val store = FakeBackupStore(BackupSettings(enabled = true, account = "jan@example.com"))
    /** Dvojice (způsob, jen Wi-Fi). */
    private val enqueued = mutableListOf<Pair<BackupStart, Boolean>>()
    private var now = 5_000L
    private val problems = mutableListOf<String?>()
    private var tokens = ArrayDeque<String?>()
    private var tokenCalls = 0
    private val cleared = mutableListOf<String>()
    private var authError: Exception? = null

    private val auth = object : DriveAuth {
        override suspend fun token(account: String): String? {
            assertEquals("jan@example.com", account)
            tokenCalls++
            authError?.let { throw it }
            return if (tokens.isEmpty()) "token" else tokens.removeFirst()
        }
        override suspend fun clear(token: String) { cleared += token }
    }
    private val processor by lazy {
        BackupProcessor(
            db.callDao(), db.transcriptDao(), db.summaryDao(), db.backupDao(), store, auth, DriveClient(ServiceHttp(), server.url("/").toString().trimEnd('/')),
            { mode, wifiOnly -> enqueued += mode to wifiOnly }, { problems += it }, { zone }, { now },
        )
    }

    @Before fun start() { server.dispatcher = drive; server.start() }
    @After fun stop() { server.close(); db.close() }

    private suspend fun insertCall(name: String? = "Petr Zkušební", minute: Int = 26, status: CallStatus = CallStatus.RECORDED): Long {
        val audio = File(tmp.root, "a$minute.m4a").apply { writeText("zvuk $minute") }
        return db.callDao().insert(
            CallEntity(
                startedAt = LocalDateTime.of(2026, 12, 18, 13, minute).atZone(zone).toInstant().toEpochMilli(),
                contactName = name, direction = CallDirection.INCOMING, audioPath = audio.path, status = status, durationSec = 60,
                audioSource = AudioSourceOption.VOICE_RECOGNITION, speakerMethod = SpeakerMethod.OFF,
            ),
        )
    }
    private suspend fun transcribe(id: Long, text: String = "Dobrý den.") {
        db.transcriptDao().replace(id, listOf(PhraseEntity(callId = id, speaker = 0, isMe = true, startMs = 3000, durationMs = 500, text = text)))
        db.summaryDao().replace(id, db.transcriptDao().getPhrases(id), SummaryEntity(id, "Nabídka", "Shrnutí.", emptyList()), emptyList(), emptyList())
    }
    private suspend fun setStatus(id: Long, status: StepStatus, error: String?) {
        val backups = db.backupDao()
        assertEquals(1, backups.queue(id))
        if (status == StepStatus.QUEUED) return
        assertEquals(1, backups.markRunning(id))
        backups.finish(id, status, error)
    }
    private suspend fun call(id: Long) = db.callDao().getById(id)!!
    private suspend fun status(id: Long) = call(id).let { it.backupStatus to it.backupError }
    private suspend fun queued() = db.backupDao().findCallIds(StepStatus.QUEUED).toSet()
    /** Zařadí hovor a projde frontu jako úloha na pozadí. */
    private suspend fun backUp(id: Long): Outcome { processor.startAfter(id); return processor.run() }

    @Test
    fun savesAudioAndTextIntoMonthFolder() = runBlocking<Unit> {
        val id = insertCall()
        transcribe(id)
        assertEquals(Outcome.DONE, backUp(id))
        val base = "Nahrávky hovorů/2026-12/2026-12-18 13-26 Petr Zkušební"
        assertEquals(listOf("$base.m4a", "$base.txt"), drive.files().map(drive::path))
        assertEquals("zvuk 26", drive.files()[0].content.decodeToString())
        assertTrue("Dobrý den." in drive.files()[1].content.decodeToString())
        assertEquals(StepStatus.DONE to null, call(id).let { it.backupStatus to it.backupError })
        assertEquals(5_000L, store.current().lastBackupAt)
    }

    @Test
    fun callWithoutTranscriptSavesOnlyAudio() = runBlocking {
        backUp(insertCall())
        assertEquals(listOf("audio/mp4"), drive.files().map { it.mime })
    }

    @Test
    fun textCanBeTurnedOff() = runBlocking {
        store.update { it.copy(includeText = false) }
        val id = insertCall()
        transcribe(id)
        backUp(id)
        assertEquals(listOf("audio/mp4"), drive.files().map { it.mime })
    }

    private fun uploadCount() = drive.requests.count {
        it.startsWith("PUT") || it.startsWith("POST /upload/") || it.startsWith("PATCH /upload/")
    }

    /** Druhá záloha po shrnutí: nahrávka se neposílá znovu, změněný text se přepíše. */
    @Test
    fun repeatedBackupMakesNoCopies() = runBlocking {
        val id = insertCall()
        backUp(id)
        transcribe(id, "První verze.")
        backUp(id)
        transcribe(id, "Druhá verze.")
        backUp(id)
        val uploads = uploadCount()
        backUp(id)
        assertEquals(uploads, uploadCount())
        assertEquals("nahrávka, dvakrát text a třikrát data", 6, uploads)
        assertEquals(2, drive.files().size)
        assertTrue("Druhá verze." in drive.files()[1].content.decodeToString())
        assertEquals(2, drive.folders())
    }

    @Test
    fun parallelBackupsShareFolders() = runBlocking {
        val ids = (1..6).map { insertCall(minute = it) }
        ids.forEach { processor.startAfter(it) }
        List(3) { async(Dispatchers.IO) { processor.run() } }.awaitAll()
        assertEquals(6, drive.files().size)
        assertEquals(2, drive.folders())
    }

    @Test
    fun interruptedUploadIsRetriedWithoutCopies() = runBlocking {
        val id = insertCall()
        drive.intercept = { if (it.method == "PUT" || it.url.encodedPath.startsWith("/upload/")) MockResponse.Builder().code(503).build() else null }
        assertEquals(Outcome.RETRY, backUp(id))
        assertEquals(StepStatus.QUEUED to "Google Disk teď neodpovídá (503)", status(id))
        drive.intercept = { null }
        assertEquals(Outcome.DONE, processor.run())
        assertEquals(1, drive.files().size)
        assertEquals(2, drive.folders())
    }

    @Test
    fun expiredTokenIsRenewedOnce() = runBlocking {
        tokens = ArrayDeque(listOf("stary", "token"))
        assertEquals(Outcome.DONE, backUp(insertCall()))
        assertEquals(listOf("stary"), cleared)
    }

    @Test
    fun withdrawnAccessIsReportedOnce() = runBlocking {
        tokens = ArrayDeque(listOf(null, null))
        val (a, b) = insertCall() to insertCall(minute = 30)
        backUp(a)
        backUp(b)
        val message = "Přihlaste se znovu ke Google Disku"
        assertEquals(StepStatus.FAILED to message, call(a).let { it.backupStatus to it.backupError })
        assertEquals(message, store.current().problem)
        assertTrue(store.current().needsSignIn)
        assertEquals(listOf<String?>(message), problems)
    }

    @Test
    fun successClearsProblem() = runBlocking {
        store.update { it.copy(problem = "x", needsSignIn = true) }
        backUp(insertCall())
        assertNull(store.current().problem)
        assertFalse(store.current().needsSignIn)
        assertEquals(listOf<String?>(null), problems)
    }

    @Test
    fun fullDriveAndMissingApiAreNamed() = runBlocking {
        for ((reason, message) in listOf(
            "storageQuotaExceeded" to "Na Google Disku není volné místo",
            "accessNotConfigured" to "V projektu Google není zapnuté Google Drive API",
            "jiny" to "Google Disk zálohu odmítl (403)",
        )) {
            drive.intercept = { FakeDrive.error(403, reason) }
            val id = insertCall()
            backUp(id)
            assertEquals(StepStatus.FAILED to message, status(id))
        }
        drive.intercept = { FakeDrive.error(403, "userRateLimitExceeded") }
        assertEquals(Outcome.RETRY, backUp(insertCall()))
    }

    @Test
    fun turnedOffBackupSendsNothing() = runBlocking {
        val id = insertCall()
        setStatus(id, StepStatus.QUEUED, null)
        store.update { it.copy(enabled = false) }
        assertEquals(Outcome.DONE, processor.run())
        processor.startAfter(id)
        assertEquals(StepStatus.NONE, call(id).backupStatus)
        assertEquals(0 to 0, drive.requests.size to enqueued.size)
    }

    @Test
    fun missingRecordingFailsAndDeletedCallIsSkipped() = runBlocking {
        val id = insertCall()
        File(call(id).audioPath!!).delete()
        backUp(id)
        assertEquals("Nahrávka chybí", call(id).backupError)
        assertNull("jeden chybějící soubor není problém celé zálohy", store.current().problem)
        val deleted = insertCall(minute = 3)
        processor.startAfter(deleted)
        db.callDao().delete(call(deleted))
        assertEquals(Outcome.DONE, processor.run())
    }

    @Test
    fun finishedCallIsQueued() = runBlocking {
        val id = insertCall()
        processor.startAfter(id)
        processor.startAfter(insertCall(minute = 1, status = CallStatus.FAILED))
        assertEquals(listOf(BackupStart.APPEND to true), enqueued)
        assertEquals(setOf(id), queued())
    }

    @Test
    fun missingAndFailedCallsAreCompleted() = runBlocking {
        val (a, b, c) = Triple(insertCall(), insertCall(minute = 1), insertCall(minute = 2))
        setStatus(a, StepStatus.DONE, null)
        setStatus(b, StepStatus.FAILED, "x")
        assertEquals(2, processor.requestMissing())
        assertEquals(setOf(b, c), queued())
        assertEquals("celá fronta je jedna úloha", 1, enqueued.size)
        assertEquals(3, processor.requestAll())
        assertEquals(BackupCounts(3, 0, 0), db.backupDao().observeCounts().first())
    }

    @Test
    fun networkChoiceReschedulesWaitingCalls() = runBlocking {
        val id = insertCall()
        processor.startAfter(id)
        processor.setWifiOnly(false)
        assertEquals(BackupStart.RESTART to false, enqueued.last())
        assertFalse(store.current().wifiOnly)
    }

    /** Zrušená úloha už frontu neuklidí; hovor by napořád „čekal na odeslání“ a rozběhnutý by blokoval úklid nahrávek. */
    @Test
    fun turningOffClearsWaitingCalls() = runBlocking {
        val waiting = insertCall()
        val interrupted = insertCall(minute = 27)
        db.backupDao().queue(waiting); db.backupDao().queue(interrupted); db.backupDao().markRunning(interrupted)
        processor.setEnabled(false)
        assertEquals(StepStatus.NONE to null, status(waiting))
        assertEquals(StepStatus.NONE to null, status(interrupted))
    }

    @Test
    fun cancelledRunReturnsToQueue() = runBlocking {
        val id = insertCall()
        authError = CancellationException("stop")
        processor.startAfter(id)
        assertTrue(runCatching { processor.run() }.exceptionOrNull() is CancellationException)
        assertEquals(StepStatus.QUEUED, call(id).backupStatus)
    }

    @Test
    fun exhaustedAttemptsAreReported() = runBlocking {
        val id = insertCall()
        authError = ServiceException.Temporary("Spojení s Google Diskem se přerušilo")
        backUp(id)
        processor.giveUp()
        assertEquals(StepStatus.FAILED to "Spojení s Google Diskem se přerušilo", call(id).let { it.backupStatus to it.backupError })
        assertEquals("Spojení s Google Diskem se přerušilo", store.current().problem)
    }

    @Test
    fun connectingRequiresSeparateOptIn() = runBlocking {
        store.update { BackupSettings(problem = "x", needsSignIn = true) }
        val id = insertCall()
        processor.connect("token")
        assertFalse(store.current().enabled)
        assertTrue(queued().isEmpty())
        processor.setEnabled(true)
        assertEquals(BackupSettings(enabled = true, account = "jan@example.com", dataSaved = true), store.current())
        assertEquals(setOf(id), queued())
        assertEquals("staré upozornění už neplatí", listOf<String?>(null), problems)
    }

    @Test
    fun turningTextOnAddsItToFinishedBackups() = runBlocking {
        val id = insertCall()
        setStatus(id, StepStatus.DONE, null)
        processor.setIncludeText(false)
        assertTrue(enqueued.isEmpty())
        processor.setIncludeText(true)
        assertEquals(setOf(id), queued())
    }

    @Test
    fun turningBackOnCompletesMissed() = runBlocking {
        processor.setEnabled(false)
        val id = insertCall()
        processor.startAfter(id)
        assertTrue(enqueued.isEmpty())
        processor.setEnabled(true)
        assertEquals(setOf(id), queued())
    }

    /** Jinak by úspěch pozdějšího hovoru schoval, že ten dřívější zálohu nemá. */
    @Test
    fun laterSuccessRetriesEarlierFailure() = runBlocking {
        val a = insertCall()
        drive.intercept = { FakeDrive.error(403, "storageQuotaExceeded") }
        backUp(a)
        drive.intercept = { null }
        val b = insertCall(minute = 30)
        backUp(b)
        assertEquals(listOf(StepStatus.DONE, StepStatus.DONE), listOf(status(a).first, status(b).first))
    }

    /** Hovor, který zálohovat nejde, upozorní jednou, ne po každém dalším hovoru. */
    @Test
    fun hopelessCallIsReportedOnce() = runBlocking {
        val bad = insertCall()
        drive.intercept = { FakeDrive.error(403, "storageQuotaExceeded") }
        backUp(bad)
        assertEquals(1, problems.size)
        // Teď odmítá jen ten první.
        for (minute in listOf(30, 31)) {
            val next = insertCall(minute = minute)
            processor.startAfter(next)
            drive.intercept = { if (runBlocking { status(next).first } == StepStatus.DONE) FakeDrive.error(403, "storageQuotaExceeded") else null }
            processor.run()
            assertEquals(StepStatus.DONE, status(next).first)
        }
        assertEquals(StepStatus.FAILED, status(bad).first)
        assertEquals("upozornění se neopakuje ani nemizí", 1, problems.size)
    }

    /** Hovor, který Disk odmítá pořád, nesmí zálohu zacyklit. */
    @Test
    fun hopelessCallIsTriedOncePerRun() = runBlocking {
        val bad = insertCall(minute = 40)
        File(call(bad).audioPath!!).delete()
        listOf(bad, insertCall(minute = 1), insertCall(minute = 2)).forEach { processor.startAfter(it) }
        assertEquals(Outcome.DONE, processor.run())
        assertEquals(BackupCounts(3, 2, 1), db.backupDao().observeCounts().first())
    }

    /** Shrnutí dorazilo, zatímco se nahrávka posílala: text se musí poslat dalším průchodem. */
    @Test
    fun changeDuringUploadIsNotLost() = runBlocking {
        val id = insertCall()
        var once = true
        drive.intercept = {
            if ((it.method == "PUT" || it.url.encodedPath.startsWith("/upload/")) && once) {
                once = false; runBlocking { transcribe(id); processor.startAfter(id) }
            }
            null
        }
        backUp(id)
        assertEquals(listOf("audio/mp4", "text/plain"), drive.files().map { it.mime })
        assertEquals(StepStatus.DONE, status(id).first)
    }

    /** Systém dá jedné úloze 10 minut; dlouhá fronta pokračuje v další. */
    @Test
    fun longQueueContinuesInNextJob() = runBlocking {
        val ids = (1..3).map { insertCall(minute = it) }
        ids.forEach { processor.startAfter(it) }
        enqueued.clear()
        drive.intercept = { now += 60_000; null }
        assertEquals(Outcome.DONE, processor.run())
        assertEquals(listOf(BackupStart.APPEND to true), enqueued)
        assertTrue(queued().isNotEmpty())
    }

    @Test
    fun signedOutStopsWholeQueue() = runBlocking {
        listOf(insertCall(minute = 1), insertCall(minute = 2)).forEach { processor.startAfter(it) }
        tokens = ArrayDeque(listOf(null, "token", "token"))
        processor.run()
        assertEquals(BackupCounts(2, 0, 2), db.backupDao().observeCounts().first())
    }

    /** Přihlášení přestalo platit uprostřed dávky; dřívější úspěch v ní výzvu nesmí smazat. */
    @Test
    fun signInRequestSurvivesEarlierSuccess() = runBlocking {
        val calls = listOf(insertCall(minute = 1), insertCall(minute = 2), insertCall(minute = 3))
        calls.forEach { processor.startAfter(it) }
        drive.intercept = { if (runBlocking { calls.any { status(it).first == StepStatus.DONE } }) FakeDrive.error(401, "authError") else null }
        tokens = ArrayDeque(listOf("token", null, null, null))
        processor.run()
        assertTrue(store.current().needsSignIn)
        assertEquals("Přihlaste se znovu ke Google Disku", store.current().problem)
    }

    @Test
    fun disconnectingForgetsAccountAndBackupState() = runBlocking {
        val id = insertCall()
        backUp(id)
        processor.disconnect()
        assertEquals(BackupSettings(), store.current())
        assertEquals(StepStatus.NONE, status(id).first)
        assertEquals("na Disku nic nemizí", 1, drive.files().size)
    }

    @Test
    fun disconnectingKeepsBackupChoices() = runBlocking {
        store.update { it.copy(wifiOnly = false, includeText = !it.includeText) }
        val text = store.current().includeText
        processor.disconnect()
        assertEquals(BackupSettings(wifiOnly = false, includeText = text), store.current())
    }

    @Test
    fun retryWithNothingLeftClearsProblem() = runBlocking {
        store.update { it.copy(problem = "x") }
        processor.retry()
        assertNull(store.current().problem)
    }

    private fun audioPaths() = drive.files().filter { it.mime == "audio/mp4" }.map { drive.path(it) }
    private suspend fun rejected(folderId: String) =
        (runCatching { processor.chooseFolder("token", folderId) }.exceptionOrNull() as? ServiceException.Rejected)?.message

    /** Co už je zálohované, se přesune s složkou a nenahrává se znovu. */
    @Test
    fun chosenFolderTakesExistingBackupAlong() = runBlocking {
        backUp(insertCall())
        val work = drive.userFolder("Práce")
        processor.chooseFolder("token", work.id)
        assertEquals(listOf("Práce/Nahrávky hovorů/2026-12/2026-12-18 13-26 Petr Zkušební.m4a"), audioPaths())
        assertEquals("Práce", store.current().folder)
        backUp(insertCall(minute = 40))
        assertEquals(2, audioPaths().count { it.startsWith("Práce/Nahrávky hovorů/2026-12/") })
        assertEquals("každá složka jen jednou", 3, drive.folders())
    }

    @Test
    fun folderCanBeChosenBeforeFirstBackupAndChangedLater() = runBlocking {
        val (a, b) = drive.userFolder("A") to drive.userFolder("B")
        processor.chooseFolder("token", a.id)
        processor.chooseFolder("token", b.id)
        processor.chooseFolder("token", b.id)
        backUp(insertCall())
        assertEquals(listOf("B/Nahrávky hovorů/2026-12/2026-12-18 13-26 Petr Zkušební.m4a"), audioPaths())
        assertEquals("B", store.current().folder)
    }

    /** Složka zálohy nejde vložit sama do sebe. */
    @Test
    fun backupFoldersCannotBeChosen() = runBlocking {
        backUp(insertCall())
        val before = audioPaths()
        drive.items.filter { it.mime == FakeDrive.FOLDER }.forEach { assertEquals("Tohle je složka samotné zálohy, vyberte jinou", rejected(it.id)) }
        assertEquals(before, audioPaths())
        assertEquals("", store.current().folder)
    }

    @Test
    fun unusableFoldersAreRefusedAndNothingMoves() = runBlocking {
        backUp(insertCall())
        val before = audioPaths()
        assertEquals("Do této složky nejde zálohovat, vyberte jinou na svém Disku", rejected("neznama"))
        assertEquals("Vyberte složku, ne soubor", rejected(drive.userFolder("a.pdf", mime = "application/pdf").id))
        drive.canAddChildren = false
        assertEquals("Do složky Cizí nemáte právo ukládat", rejected(drive.userFolder("Cizí").id))
        assertEquals(before, audioPaths())
        assertEquals("", store.current().folder)
    }

    /** Složku smazanou na Disku založí záloha znovu přímo na Disku a nastavení nesmí tvrdit něco jiného. */
    @Test
    fun recreatedFolderForgetsOldLocation() = runBlocking {
        processor.chooseFolder("token", drive.userFolder("Práce").id)
        drive.items.clear()
        backUp(insertCall())
        assertEquals(listOf("Nahrávky hovorů/2026-12/2026-12-18 13-26 Petr Zkušební.m4a"), audioPaths())
        assertEquals("", store.current().folder)
    }

    /** Složka si jméno nechá i po změně jazyka aplikace, nastavení proto ukazuje to skutečné. */
    @Test
    fun folderKeepsItsNameInAnotherLanguage() = runBlocking {
        backUp(insertCall())
        assertEquals("Nahrávky hovorů", store.current().ownFolder)
        store.update { it.copy(ownFolder = "") }
        Texts.language = AppLanguage.ENGLISH
        try {
            backUp(insertCall(minute = 30))
        } finally {
            Texts.language = AppLanguage.CZECH
        }
        assertEquals("Nahrávky hovorů", store.current().ownFolder)
        assertTrue(audioPaths().all { it.startsWith("Nahrávky hovorů/2026-12/") })
    }

    private fun saved() = CallBackup.parse(drive.data().single().content.decodeToString())!!

    @Test
    fun dataForRestoreAreSavedApart() = runBlocking<Unit> {
        val id = insertCall()
        transcribe(id)
        backUp(id)
        assertEquals("Nahrávky hovorů/Data pro obnovu/2026-12-18 13-26 Petr Zkušební.json", drive.path(drive.data().single()))
        assertEquals("Dobrý den.", saved().phrases.single().text)
        assertEquals("Nabídka", saved().summary!!.title)
        store.update { it.copy(includeText = false) }
        backUp(id)
        assertEquals("uložené přepisy zůstávají", 1, saved().phrases.size)
    }

    @Test
    fun reEnablingWithMissingLocalTranscriptPreservesCloudText() = runBlocking {
        val id = insertCall()
        transcribe(id)
        backUp(id)
        processor.setEnabled(false)
        db.transcriptDao().deletePhrases(id)
        processor.setEnabled(true)
        processor.run()
        assertEquals("Dobrý den.", saved().phrases.single().text)
    }

    @Test
    fun cleanedAudioWithoutConsentDoesNotUploadContactOnly() = runBlocking {
        val id = insertCall()
        transcribe(id)
        db.callDao().update(call(id).copy(audioPath = null))
        processor.setIncludeText(false)
        backUp(id)
        assertTrue(drive.data().isEmpty())
        assertEquals(0, db.backupDao().observeCounts(false).first().total)
        assertEquals(StepStatus.NONE, status(id).first)
    }

    /** Bez souhlasu s přepisy v záloze nesmí odejít ani v datech. */
    @Test
    fun dataWithoutTextHoldOnlyTheCall() = runBlocking {
        store.update { it.copy(includeText = false) }
        val id = insertCall()
        transcribe(id)
        backUp(id)
        assertEquals(CallBackup(call(id).startedAt, durationSec = 60, name = "Petr Zkušební", direction = CallDirection.INCOMING), saved())
    }

    /** Hovory zálohované starší verzí data nemají; doplní se jednou a nahrávky se neposílají znovu. */
    @Test
    fun olderBackupsGetTheirData() = runBlocking {
        val id = insertCall()
        backUp(id)
        drive.items.removeAll { it.tags["kind"] == "data" }
        processor.recover(); processor.run()
        assertEquals(1, drive.data().size)
        assertEquals("jedna nahrávka a dvakrát data", 3, uploadCount())
        processor.recover()
        assertTrue(queued().isEmpty())
    }

    @Test
    fun cleanedRecordingKeepsItsTextBackedUp() = runBlocking {
        val id = insertCall()
        transcribe(id)
        db.summaryDao().insertTasks(listOf(TaskEntity(callId = id, text = "Zavolat", owner = TaskOwner.ME, due = null)))
        backUp(id)
        db.callDao().update(call(id).copy(audioPath = null))
        db.summaryDao().setTaskDone(db.summaryDao().observeTasks(id).first().single().id, true)
        assertEquals(setOf(id), queued())
        processor.run()
        assertTrue(saved().tasks.single().done)
        assertEquals(StepStatus.DONE, status(id).first)
        assertEquals(1, audioPaths().size)
    }

    /** Větší dávka (>5 hovorů) vezme token jednou, načte seznam hromadně, drží složky v paměti a šetří zápisy do DataStore. */
    @Test
    fun largeBatchReusesTokenCachesFoldersPrefetchesAndThrottlesStoreWrites() = runBlocking {
        var updates = 0
        val countingStore = object : BackupSettingsStore by store {
            override suspend fun update(transform: (BackupSettings) -> BackupSettings) {
                updates++
                store.update(transform)
            }
        }
        val batchProcessor = BackupProcessor(
            db.callDao(), db.transcriptDao(), db.summaryDao(), db.backupDao(), countingStore, auth,
            DriveClient(ServiceHttp(), server.url("/").toString().trimEnd('/')),
            { mode, wifiOnly -> enqueued += mode to wifiOnly }, { problems += it }, { zone }, { now },
        )
        val ids = (1..8).map { insertCall(minute = it) }
        ids.forEach { batchProcessor.startAfter(it) }
        drive.requests.clear(); tokenCalls = 0; updates = 0
        assertEquals(Outcome.DONE, batchProcessor.run())
        assertEquals("jeden token pro celou dávku", 1, tokenCalls)
        assertEquals(8, drive.files().size)
        assertEquals(8, drive.data().size)
        // 3 prefetch list() + 3 folder find() (root, data-folder, month) — ne 8*3=24 find() + složky pro každý hovor.
        val gets = drive.requests.count { it.startsWith("GET /drive/v3/files") }
        assertTrue("čekalo se málo GET požadavků díky prefetch+cache, bylo $gets", gets <= 8)
        // Zápis do DataStore jen pro založení root složky (folder="") + jeden finální lastBackupAt.
        assertTrue("throttlovaný zápis lastBackupAt, bylo $updates zápisů", updates <= 3)
        assertEquals(now, store.current().lastBackupAt)
    }

    /** Vypršení tokenu uprostřed dávky ho jednou obnoví a zbytek hovorů dokončí. */
    @Test
    fun midBatchTokenExpiryRefreshesOnce() = runBlocking {
        val ids = (1..4).map { insertCall(minute = it) }
        ids.forEach { processor.startAfter(it) }
        drive.tokens += "prvni"
        tokens = ArrayDeque(listOf("prvni", "token"))
        var uploadsSeen = 0
        drive.intercept = { req ->
            if (req.url.encodedPath.startsWith("/upload/") && ++uploadsSeen == 3) {
                drive.tokens.remove("prvni")
            }
            null
        }
        assertEquals(Outcome.DONE, processor.run())
        assertEquals(listOf("prvni"), cleared)
        assertEquals(4, drive.files().size)
    }

    /** M4: Změna účtu uprostřed dávky zahodí celý BatchState (token, složky i přednačtený seznam). */
    @Test
    fun accountSwitchMidBatchResetsCachedFoldersAndToken() = runBlocking {
        val accountsSeen = mutableListOf<String>()
        val switchAuth = object : DriveAuth {
            override suspend fun token(account: String): String {
                accountsSeen += account
                return "token"
            }
            override suspend fun clear(token: String) = Unit
        }
        val switchProcessor = BackupProcessor(
            db.callDao(), db.transcriptDao(), db.summaryDao(), db.backupDao(), store, switchAuth,
            DriveClient(ServiceHttp(), server.url("/").toString().trimEnd('/')),
            { mode, wifiOnly -> enqueued += mode to wifiOnly }, { problems += it }, { zone }, { now },
        )
        val ids = (1..3).map { insertCall(minute = it) }
        ids.forEach { switchProcessor.startAfter(it) }
        var switched = false
        drive.intercept = { req ->
            if (!switched && req.url.encodedPath.startsWith("/upload/")) {
                switched = true
                runBlocking { store.update { it.copy(account = "druhy@example.com") } }
            }
            null
        }
        assertEquals(Outcome.DONE, switchProcessor.run())
        assertEquals(listOf("jan@example.com", "druhy@example.com"), accountsSeen)
        // Po přepnutí účtu se musí složky dohledat znovu (root + month + data-folder pro oba účty).
        val folderFinds = drive.requests.count { it == "GET /drive/v3/files" }
        assertTrue("složky se dohledaly znovu pro druhý účet, GET=$folderFinds", folderFinds >= 6)
    }
}
