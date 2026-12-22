package cz.hnizdil.callrecorder.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cz.hnizdil.callrecorder.backup.BackupSettings
import cz.hnizdil.callrecorder.backup.FakeBackupStore
import cz.hnizdil.callrecorder.settings.AppSettings
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.FakeAppSettingsStore
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AudioCleanerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
        .allowMainThreadQueries().build()
    private val settings = FakeAppSettingsStore(AppSettings(keepAudioDays = 30))
    private val backup = FakeBackupStore()
    private val cleaner by lazy { AudioCleaner(db.callDao(), db.transcriptDao(), CallStorage(tmp.root), settings, backup, clock = { days(100) }) }

    @After fun close() = db.close()

    private fun days(n: Int) = TimeUnit.DAYS.toMillis(n.toLong())
    private fun file(name: String) = File(tmp.root, name)

    private suspend fun call(name: String, day: Int, transcript: StepStatus = StepStatus.DONE, backup: StepStatus = StepStatus.NONE, local: Boolean = false): Long {
        listOf("m4a", "lev", "flac").forEach { file("$name.$it").writeText("x") }
        val id = db.callDao().insert(
            CallEntity(
                startedAt = days(day), audioPath = file("$name.m4a").path, originalPath = file("$name.flac").path, status = CallStatus.RECORDED,
                transcriptStatus = transcript, backupStatus = backup, localOnly = local, audioSource = AudioSourceOption.MIC, speakerMethod = SpeakerMethod.OFF,
            ),
        )
        db.transcriptDao().insertPhrases(listOf(PhraseEntity(callId = id, speaker = 0, isMe = true, startMs = 0, durationMs = 1, text = "Ano.")))
        return id
    }

    @Test
    fun oldTranscribedAudioIsDeletedButTextStays() = runTest {
        val old = call("stary", 60)
        val fresh = call("novy", 90)
        val unread = call("neprepsany", 60, StepStatus.FAILED)
        assertEquals(1, cleaner.count(30))
        cleaner.clean()
        assertNull(db.callDao().getById(old)!!.audioPath)
        assertEquals(1, db.transcriptDao().countPhrases(old))
        assertEquals(listOf("neprepsany", "novy"), tmp.root.listFiles()!!.map { it.nameWithoutExtension }.distinct().sorted())
        assertTrue(db.callDao().getById(fresh)!!.audioPath != null && db.callDao().getById(unread)!!.audioPath != null)
    }

    /**
     * Původní bezztrátová nahrávka je jen záloha pro přepis. Po měsíci odejde i u hovoru bez přepisu, pokud jde
     * běžná nahrávka přehrát; čekající přepis ji ještě potřebuje.
     */
    @Test
    fun oldOriginalsGoEvenWithoutTranscript() = runTest {
        settings.update { it.copy(keepAudioDays = null) }
        val playable = mutableSetOf("bez-prepisu", "ceka", "cerstvy", "jen-z-originalu")
        val cleaner = AudioCleaner(db.callDao(), db.transcriptDao(), CallStorage(tmp.root), settings, backup, clock = { days(100) },
            playable = { audio, _ -> audio.nameWithoutExtension in playable })
        val old = call("bez-prepisu", 60, StepStatus.FAILED)
        val waiting = call("ceka", 60, StepStatus.QUEUED)
        val fresh = call("cerstvy", 80, StepStatus.FAILED)
        val broken = call("vadny", 60, StepStatus.FAILED)
        // Přepis si original nechal schválně: běžnou nahrávku služba nepřečetla, i když se tváří přehratelně.
        val kept = call("jen-z-originalu", 60, StepStatus.DONE)
        cleaner.clean()
        assertNull(db.callDao().getById(old)!!.originalPath)
        assertFalse(file("bez-prepisu.flac").exists())
        assertTrue(file("bez-prepisu.m4a").exists())
        for (id in listOf(waiting, fresh, broken, kept)) assertTrue(db.callDao().getById(id)!!.originalPath != null)
        assertTrue(file("ceka.flac").exists() && file("cerstvy.flac").exists() && file("vadny.flac").exists())
    }

    @Test
    fun nothingIsDeletedUnlessAsked() = runTest {
        settings.update { it.copy(keepAudioDays = null) }
        call("stary", 1)
        cleaner.clean()
        assertTrue(file("stary.m4a").exists())
    }

    /** Se zapnutou zálohou se smí smazat jen to, co už na Disku je; soukromé hovory tam nikdy nebudou. */
    @Test
    fun audioWaitsForItsBackup() = runTest {
        backup.update { BackupSettings(enabled = true) }
        call("ceka", 60, backup = StepStatus.QUEUED)
        call("hotovy", 60, backup = StepStatus.DONE)
        call("soukromy", 60, local = true)
        assertEquals(2, cleaner.count(30))
        cleaner.clean()
        assertEquals(0, cleaner.count(30))
        assertTrue(file("ceka.m4a").exists())
        assertFalse(file("hotovy.m4a").exists())
        assertFalse(file("soukromy.m4a").exists())
    }
}
