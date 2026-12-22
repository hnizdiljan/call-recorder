package cz.hnizdil.callrecorder.backup

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cz.hnizdil.callrecorder.data.AppDatabase
import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.CallStorage
import cz.hnizdil.callrecorder.data.PhraseEntity
import cz.hnizdil.callrecorder.data.PrivacyRule
import cz.hnizdil.callrecorder.data.StepStatus
import cz.hnizdil.callrecorder.data.SummaryEntity
import cz.hnizdil.callrecorder.data.TaskEntity
import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.data.ftsQuery
import cz.hnizdil.callrecorder.processing.BackupNetwork
import cz.hnizdil.callrecorder.processing.Outcome
import cz.hnizdil.callrecorder.processing.ServiceException
import cz.hnizdil.callrecorder.processing.ServiceHttp
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.MicMode
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import cz.hnizdil.callrecorder.ui.settings.restoreText
import java.io.File
import java.io.IOException
import java.time.ZoneId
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RestoreProcessorTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private val drive = FakeDrive(server)
    private val graph = FakeOneDrive()
    private val client by lazy { DriveClient(ServiceHttp(), server.url("/").toString().trimEnd('/')) }
    private val store = FakeBackupStore(BackupSettings(enabled = true, account = "jan@example.com"))
    private var token: String? = "token"
    private val auth = object : DriveAuth {
        override suspend fun token(account: String) = token
        override suspend fun clear(token: String) = Unit
    }
    private val enqueued = mutableListOf<BackupStart>()
    private val problems = mutableListOf<String?>()
    private val rules = mutableMapOf<String?, PrivacyRule>()
    private var keepDays: Int? = null
    private var now = DAY * 100

    /** Telefon: databáze a soubory. */
    private inner class Phone(name: String) {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).allowMainThreadQueries().build()
        val root = File(tmp.root, name)
        val backup = BackupProcessor(db.callDao(), db.transcriptDao(), db.summaryDao(), db.backupDao(), store, auth, client, { _, _ -> }, { }, { ZoneId.of("UTC") }, { now }, graph.auth(store))
        val restore = RestoreProcessor(
            db.backupDao(), CallStorage(root), store, auth, client, { mode, _ -> enqueued += mode }, { problems += it },
            { number, name -> rules[number] ?: rules[name] }, { keepDays }, { 7 }, { now }, graph.auth(store),
        )
        suspend fun calls() = db.callDao().observeAll().first()
        suspend fun restoreAll() { restore.start(restore.check()); assertEquals(Outcome.DONE, restore.run()) }
    }
    private val old by lazy { Phone("stary") }
    private val new by lazy { Phone("novy") }

    @Before fun start() { server.dispatcher = drive; server.start() }
    @After fun stop() { server.close(); old.db.close(); new.db.close() }

    private suspend fun backedUpCall(day: Long = 99, name: String? = "Jan Novák", transcript: Boolean = true, alsoCalled: String? = null, app: String? = null): CallEntity {
        old.root.mkdirs()
        val id = old.db.callDao().insert(
            CallEntity(
                startedAt = day * DAY, endedAt = day * DAY + 60_000, durationSec = 60, phoneNumber = "+420777123456", contactName = name,
                direction = CallDirection.INCOMING, audioPath = File(old.root, "a$day.m4a").apply { writeText("zvuk $day") }.path,
                audioSource = AudioSourceOption.VOICE_RECOGNITION, speakerMethod = SpeakerMethod.OFF, status = CallStatus.RECORDED,
                levelsCsv = "-20,-30", micMode = MicMode.DIRECT, otherCallers = alsoCalled, app = app,
            ),
        )
        if (transcript) {
            val phrase = PhraseEntity(callId = id, speaker = 1, isMe = false, startMs = 3_000, durationMs = 500, text = "Pošlu fakturu.", correctedText = "Pošlu fakturu zítra.")
            old.db.transcriptDao().replace(id, listOf(phrase))
            old.db.summaryDao().replace(id, old.db.transcriptDao().getPhrases(id), SummaryEntity(id, "Faktura", "Shrnutí.", listOf("a", "b")), emptyList(), emptyList())
            old.db.summaryDao().insertTasks(listOf(TaskEntity(callId = id, text = "Zaplatit", owner = TaskOwner.ME, due = "2026-12-24", time = "10:00", done = true)))
        }
        old.backup.startAfter(id); old.backup.run()
        return old.db.callDao().getById(id)!!
    }

    @Test
    fun oneDriveRetryAndRestoreAcrossAccounts() = runBlocking<Unit> {
        val original = backedUpCall(app = "com.microsoft.teams")
        val privateCall = backedUpCall(98)
        old.db.callDao().update(privateCall.copy(localOnly = true))
        old.backup.disconnect()
        old.backup.connectMicrosoft { assertEquals("123", it.code) }
        assertFalse(store.current().enabled)
        old.backup.run()
        assertTrue(graph.files.isEmpty())
        graph.failAfterWrite = true
        old.backup.setEnabled(true)
        assertEquals(Outcome.RETRY, old.backup.run())
        new.restoreAll()
        assertTrue(new.calls().isEmpty())
        assertTrue(store.current().restoreProblem != null)
        graph.files["${original.startedAt}.json"] = "{"
        new.restoreAll()
        assertTrue(new.calls().isEmpty())
        assertEquals(Outcome.DONE, old.backup.run())
        assertEquals(3, graph.files.size)
        assertTrue(graph.files.keys.all { it.startsWith("${original.startedAt}.") })
        assertTrue("Zaplatit" in graph.files.getValue("${original.startedAt}.txt"))
        old.backup.setEnabled(false)
        old.db.callDao().delete(original)
        val missing = new.restore.check()
        assertEquals(Missing(1, 0), missing)
        graph.expireDownload = true
        new.restore.start(missing)
        assertEquals(Outcome.RETRY, new.restore.run())
        assertFalse(store.current().needsSignIn)
        assertEquals(Outcome.DONE, new.restore.run())
        new.restoreAll()
        val back = new.calls().single()
        assertEquals("com.microsoft.teams", back.app)
        assertEquals("zvuk 99", File(back.audioPath!!).readText())
        assertEquals("Pošlu fakturu.", new.db.transcriptDao().getPhrases(back.id).single().text)
        assertEquals("Faktura", new.db.summaryDao().observeSummary(back.id).first()?.title)
        assertEquals("Zaplatit", new.db.summaryDao().observeTasks(back.id).first().single().text)
        new.backup.disconnect()
        assertTrue(store.current().encryptedRefresh.isEmpty())
        assertEquals(3, graph.files.size)
    }

    @Test
    fun rotatingTokenSurvivesBrokenGraphResponseAndPollingRetries() = runBlocking<Unit> {
        backedUpCall()
        old.backup.disconnect()
        graph.failPoll = true
        old.backup.connectMicrosoft { }
        val error = runCatching { graph.auth(store, "").token("personal") }.exceptionOrNull()
        assertTrue(error is ServiceException.Rejected)
        assertEquals("", graph.lastRefresh)
        old.backup.setEnabled(true)
        graph.badAccountResponse = true
        assertEquals(Outcome.RETRY, old.backup.run())
        assertEquals("initial", graph.lastRefresh)
        graph.badAccountResponse = false
        graph.forbidden = true
        assertEquals(Outcome.DONE, old.backup.run())
        assertEquals("rotated", graph.lastRefresh)
        assertFalse(store.current().needsSignIn)
        assertTrue(store.current().problem != null)
        assertTrue(graph.files.isEmpty())
    }

    @Test
    fun wifiLossStopsBeforeNextRequestAndStoppedWorkCannotReportFailure() = runBlocking<Unit> {
        backedUpCall()
        old.backup.disconnect()
        old.backup.connectMicrosoft { }
        old.backup.setEnabled(true)
        val network = BackupNetwork { graph.files.isEmpty() }
        assertEquals(Outcome.RETRY, kotlinx.coroutines.withContext(network) { old.backup.run() })
        assertTrue(network.interrupted)
        assertEquals(1, graph.files.size)
        assertEquals(Outcome.DONE, old.backup.run())
        assertEquals(3, graph.files.size)
        old.backup.setEnabled(false)
        old.backup.giveUp()
        new.restore.stop()
        new.restore.giveUp()
        assertNull(store.current().problem)
        assertNull(store.current().restoreProblem)
    }

    @Test
    fun becomingPrivateDuringAudioStopsFurtherWrites() = runBlocking<Unit> {
        val call = backedUpCall()
        old.backup.disconnect()
        old.backup.connectMicrosoft { }
        graph.afterWrite = {
            runBlocking {
                val current = old.db.callDao().getById(call.id)!!
                old.db.callDao().update(current.copy(localOnly = true))
            }
        }
        old.backup.setEnabled(true)
        old.backup.run()
        assertEquals(setOf("${call.startedAt}.m4a"), graph.files.keys)
        assertEquals(StepStatus.NONE, old.calls().single().backupStatus)
    }

    @Test
    fun oneDriveWithoutTextAndMismatchedDrive() = runBlocking<Unit> {
        val call = backedUpCall()
        old.backup.disconnect()
        old.backup.connectMicrosoft { }
        old.backup.setIncludeText(false)
        old.backup.setEnabled(true)
        graph.driveId = "wrong"
        old.backup.run()
        assertTrue(graph.files.isEmpty())
        assertTrue(store.current().needsSignIn)
        graph.driveId = "personal"
        old.backup.retry()
        old.backup.run()
        assertEquals(2, graph.files.size)
        assertFalse(graph.files.keys.any { it.endsWith(".txt") })
        val data = CallBackup.parse(graph.files.getValue("${call.startedAt}.json"))!!
        assertTrue(data.phrases.isEmpty() && data.tasks.isEmpty() && data.summary == null)
    }

    @Test
    fun newPhoneGetsEverythingBack() = runBlocking<Unit> {
        val call = backedUpCall()
        assertEquals(Missing(1, 0), new.restore.check())
        new.restoreAll()
        val back = new.calls().single()
        assertEquals(call.copy(id = back.id, audioPath = back.audioPath), back)
        assertEquals("zvuk 99", File(back.audioPath!!).readText())
        assertEquals(
            old.db.transcriptDao().getPhrases(call.id).map { it.copy(id = 0, callId = 0) },
            new.db.transcriptDao().getPhrases(back.id).map { it.copy(id = 0, callId = 0) },
        )
        assertEquals(SummaryEntity(back.id, "Faktura", "Shrnutí.", listOf("a", "b")), new.db.summaryDao().observeSummary(back.id).first())
        assertEquals(listOf("Zaplatit 2026-12-24 10:00 true"), new.db.summaryDao().observeTasks(back.id).first().map { "${it.text} ${it.due} ${it.time} ${it.done}" })
        assertEquals("jde v něm hledat", listOf(back.id), new.db.transcriptDao().searchCalls(ftsQuery("faktur")!!))
        assertNull(store.current().restore)
        assertEquals(Missing(0, 0), new.restore.check())
        assertEquals(listOf(File(back.audioPath!!).name), new.root.list()!!.toList())
    }

    @Test
    fun whatIsHereIsNotTouched() = runBlocking {
        backedUpCall(99); backedUpCall(98); backedUpCall(97)
        val kept = old.calls().first()
        old.db.callDao().delete(old.calls().last())
        old.restoreAll()
        assertEquals(3, old.calls().size)
        assertEquals(kept, old.calls().first())
    }

    /** Záloha ze starší verze: jen nahrávka, jméno je v názvu souboru. */
    @Test
    fun recordingWithoutDataIsRestoredToo() = runBlocking {
        backedUpCall(transcript = false); backedUpCall(98, name = null, transcript = false)
        drive.items.removeAll { it.tags["kind"] == "data" }
        new.restoreAll()
        assertEquals(listOf("Jan Novák" to null, null to "+420777123456"), new.calls().map { it.contactName to it.phoneNumber })
        assertEquals("délka se přečte z nahrávky", 7, new.calls().first().durationSec)
        assertEquals(CallBackup(1), CallBackup.fromFileName(1, "přejmenováno.m4a"))
        assertEquals(CallBackup(1), CallBackup.fromFileName(1, "2026-12-18 13-26 Skryté číslo.m4a"))
    }

    @Test
    fun oldRecordingsAreNotDownloadedJustToBeDeleted() = runBlocking {
        backedUpCall(99); backedUpCall(50)
        keepDays = 30
        new.restoreAll()
        assertEquals(listOf(true, false), new.calls().map { it.audioPath != null })
        keepDays = null
        assertEquals(Missing(0, 1), new.restore.check())
        new.restoreAll()
        assertTrue(new.calls().all { it.audioPath != null })
    }

    @Test
    fun privateContactStaysPrivate() = runBlocking {
        backedUpCall()
        rules["Jan Novák"] = PrivacyRule.LOCAL_ONLY
        new.restoreAll()
        assertTrue(new.calls().single().localOnly)
    }

    /** Soukromý se kontakt stal až po záloze a do hovoru se jen přidal; obnova ho nesmí pustit dál. */
    @Test
    fun callJoinedByPrivateContactStaysPrivate() = runBlocking {
        backedUpCall(alsoCalled = "Maminka")
        rules["Maminka"] = PrivacyRule.LOCAL_ONLY
        new.restoreAll()
        assertTrue(new.calls().single().localOnly)
        assertEquals("Maminka", new.calls().single().otherCallers)
    }

    private fun isAudio(path: String) = drive.items.any { path.endsWith("/" + it.id) && it.mime == "audio/mp4" }

    @Test
    fun outageIsRetriedAndLeavesNoRubbish() = runBlocking {
        backedUpCall()
        new.restore.start(new.restore.check())
        drive.intercept = { if (it.url.queryParameter("alt") == "media" && isAudio(it.url.encodedPath)) MockResponse.Builder().code(503).build() else null }
        assertEquals(Outcome.RETRY, new.restore.run())
        assertEquals(RestoreStep.AUDIO, store.current().restore)
        assertNull(new.calls().single().audioPath)
        // Hovor smazaný během obnovy se při pokračování nevrátí.
        new.db.callDao().delete(new.calls().single())
        drive.intercept = { null }
        assertEquals(Outcome.DONE, new.restore.run())
        assertTrue(new.calls().isEmpty())
        assertTrue(new.root.list().orEmpty().isEmpty())
    }

    @Test
    fun damagedOrMissingFileDoesNotStopTheRest() = runBlocking {
        backedUpCall(99); backedUpCall(98)
        val broken = drive.files().first { it.mime == "audio/mp4" }
        drive.intercept = {
            if (it.url.encodedPath.endsWith("/" + broken.id) && it.url.queryParameter("alt") == "media") MockResponse.Builder().body("useknuto").build() else null
        }
        new.restoreAll()
        assertEquals(listOf(false, true), new.calls().map { it.audioPath != null })
        assertEquals(1, new.root.list()!!.size)
        assertEquals("Něco se z Disku nestáhlo, zkuste obnovu znovu", store.current().restoreProblem)
        drive.data().first().content = "něco jiného".toByteArray()
        val third = Phone("treti")
        third.restoreAll()
        assertEquals("Jan Novák", third.calls().first().contactName)
        third.db.close()
    }

    @Test
    fun longRestoreContinuesAndCanBeStopped() = runBlocking {
        drive.pageSize = 100
        (80L..99L).forEach { backedUpCall(it) }
        new.restore.start(new.restore.check())
        // Stahuje se ve více vláknech, přičtení se nesmí ztratit.
        drive.intercept = { synchronized(drive) { now += 100_000 }; null }
        assertEquals(Outcome.DONE, new.restore.run())
        assertEquals(listOf(BackupStart.RESTART, BackupStart.APPEND), enqueued)
        val here = new.calls().size
        assertTrue("$here", here in 1..19)
        new.restore.stop()
        new.restore.run()
        assertEquals(here, new.calls().size)
    }

    @Test
    fun signedOutIsReported() = runBlocking {
        new.restore.start(Missing(1, 0))
        token = null
        assertEquals(Outcome.DONE, new.restore.run())
        assertTrue(store.current().needsSignIn)
        assertNull(store.current().restore)
        assertEquals(listOf<String?>("Přihlaste se znovu ke Google Disku"), problems)
    }

    @Test
    fun dialogSaysWhatWillHappen() {
        assertEquals("V záloze jsou navíc 2 hovory. Vrátí se i ty, které jste v telefonu smazali.", restoreText(Missing(2, 0)).substringBefore(" Soukromé"))
        assertFalse("navíc" in restoreText(Missing(0, 1)))
    }

    private companion object { const val DAY = 86_400_000L }

    /** Úklid se hovorů bez přepisu netýká, jinak by z nich nezbylo nic. */
    @Test
    fun oldCallWithoutTranscriptGetsItsRecording() = runBlocking {
        backedUpCall(50, transcript = false)
        keepDays = 30
        new.restoreAll()
        assertTrue(new.calls().single().audioPath != null)
    }

    /** Systém úlohu zastavil mezi stažením a zápisem do databáze. */
    @Test
    fun finishedDownloadIsReused() = runBlocking {
        backedUpCall()
        new.root.mkdirs()
        val left = CallStorage(new.root).restoredFile(99 * DAY, "m4a").apply { writeText("zvuk 99") }
        new.restoreAll()
        assertEquals(left.path, new.calls().single().audioPath)
        assertEquals(1, new.root.list()!!.size)
        assertEquals("stahují se jen data", 1, drive.requests.count { it.startsWith("GET /drive/v3/files/id") })
    }

    @Test
    fun networkChoiceAppliesToRunningRestore() = runBlocking {
        new.restore.networkChanged()
        assertTrue(enqueued.isEmpty())
        new.restore.start(Missing(1, 0)); new.restore.networkChanged()
        assertEquals(listOf(BackupStart.RESTART, BackupStart.RESTART), enqueued)
    }

    @Test
    fun malformedTaskDatesAreIgnored() = runBlocking {
        backedUpCall()
        val data = drive.data().single()
        val backup = CallBackup.parse(data.content.decodeToString())!!.copy(
            tasks = listOf(
                CallBackup.Task("Špatné datum", TaskOwner.ME, due = "zítra", time = "10:00"),
                CallBackup.Task("Špatný čas", TaskOwner.ME, due = "2026-12-24", time = "25:99"),
                CallBackup.Task("Platný", TaskOwner.ME, due = "2026-12-24", time = "10:00"),
            ),
        )
        data.content = backup.toText().toByteArray()
        new.restoreAll()
        val back = new.calls().single()
        assertEquals(
            listOf("Špatné datum null null", "Špatný čas 2026-12-24 null", "Platný 2026-12-24 10:00"),
            new.db.summaryDao().observeTasks(back.id).first().map { "${it.text} ${it.due} ${it.time}" },
        )
    }

    /** Hromadná obnova stahuje paralelně, kontroluje MD5 za letu a omezuje zápisy restoreLeft. */
    @Test
    fun batchRestoreThrottlesProgressUpdatesAndRestoresAll() = runBlocking {
        drive.pageSize = 100
        (88L..99L).forEach { backedUpCall(it) }
        var updates = 0
        val countingStore = object : BackupSettingsStore by store {
            override suspend fun update(transform: (BackupSettings) -> BackupSettings) {
                updates++
                store.update(transform)
            }
        }
        val phone = Phone("davka")
        val restore = RestoreProcessor(
            phone.db.backupDao(), CallStorage(phone.root), countingStore, auth, client,
            { mode, _ -> enqueued += mode }, { problems += it }, { _, _ -> null }, { null }, { 7 }, { now },
        )
        restore.start(restore.check())
        updates = 0
        assertEquals(Outcome.DONE, restore.run())
        assertEquals(12, phone.calls().size)
        assertTrue(phone.calls().all { it.audioPath != null && File(it.audioPath!!).exists() })
        // 12 hovorů + 12 nahrávek = 24 položek; s throttlingem (po 10) výrazně méně zápisů než 24.
        assertTrue("zápisy restoreLeft jsou omezené, bylo $updates", updates <= 10)
        phone.db.close()
    }

    /** Plné úložiště (ENOSPC) není přechodný výpadek sítě – obnova hned skončí s jasnou hláškou. */
    @Test
    fun enospcIsRecognizedAndNotRetriedAsNetworkError() = runBlocking {
        assertTrue(ServiceHttp.isNoSpace(IOException("write failed: ENOSPC (No space left on device)")))
        assertTrue(ServiceHttp.isNoSpace(IOException("outer", IOException("No space left on device"))))
        assertFalse(ServiceHttp.isNoSpace(IOException("Connection reset by peer")))

        val noSpaceAuth = object : DriveAuth {
            override suspend fun token(account: String) = throw ServiceException.NoSpace()
            override suspend fun clear(token: String) = Unit
        }
        val restore = RestoreProcessor(
            new.db.backupDao(), CallStorage(new.root), store, noSpaceAuth, client,
            { mode, _ -> enqueued += mode }, { problems += it }, { _, _ -> null }, { null }, { 7 }, { now },
        )
        restore.start(Missing(1, 0))
        assertEquals(Outcome.DONE, restore.run())
        assertNull(store.current().restore)
        assertEquals("V telefonu není dost volného místa", store.current().restoreProblem)
    }

    /** M3 & L2: Souběžné stahování respektuje 300MB rezervu přes rezervované bajty a restoreLeft je přísně klesající. */
    @Test
    fun parallelDownloadsRespectFreeSpaceReserveAndKeepProgressMonotonic() = runBlocking {
        drive.pageSize = 100
        (95L..99L).forEach { backedUpCall(it) }
        val leftHistory = mutableListOf<Int>()
        val trackingStore = object : BackupSettingsStore by store {
            override suspend fun update(transform: (BackupSettings) -> BackupSettings) {
                val before = store.current().restoreLeft
                store.update(transform)
                val after = store.current().restoreLeft
                if (after != before && store.current().restore == RestoreStep.AUDIO) leftHistory += after
            }
        }
        // Nastavíme volné místo tak, aby se vešly nejvýš 2 nahrávky nad 300MB rezervu → 3. souběžný soubor musí narazit na limit.
        val audioSize = drive.files().first { it.mime == "audio/mp4" }.content.size.toLong()
        val reserve = 300L * 1024 * 1024
        val phone = Phone("malo-mista")
        val tightRestore = RestoreProcessor(
            phone.db.backupDao(), CallStorage(phone.root), trackingStore, auth, client,
            { mode, _ -> enqueued += mode }, { problems += it }, { _, _ -> null }, { null }, { 7 }, { now },
            freeSpace = { reserve + audioSize * 2 - 1 },
        )
        tightRestore.start(tightRestore.check())
        // Spomalíme stahování audia, aby běželo souběžně a ověřilo sdílené reservedBytes.
        drive.intercept = { req ->
            if (req.url.queryParameter("alt") == "media" && isAudio(req.url.encodedPath)) Thread.sleep(80)
            null
        }
        assertEquals(Outcome.DONE, tightRestore.run())
        assertEquals("V telefonu není dost místa, nahrávky se neobnovily všechny", store.current().restoreProblem)
        assertTrue("restoreLeft nesmí skákat zpět nahoru: $leftHistory", leftHistory.zipWithNext().all { (a, b) -> b <= a })
        phone.db.close()
    }
}
