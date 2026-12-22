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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CallDaoTest {
    private val db = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java,
    ).allowMainThreadQueries().build()
    private val dao = db.callDao()

    @After fun close() = db.close()

    private fun call(startedAt: Long, status: CallStatus = CallStatus.RECORDED) = CallEntity(
        startedAt = startedAt,
        audioSource = AudioSourceOption.MIC,
        speakerMethod = SpeakerMethod.OFF,
        status = status,
    )

    /** Podle dalších lidí v hovoru se pozná soukromý kontakt; nahrávač je proto zapsat musí. */
    @Test
    fun narrowQueriesReturnOnlyWhatIsNeeded() = runTest {
        val public = dao.insert(call(300).copy(contactName = "Jan", phoneNumber = "+420777111222", transcriptStatus = StepStatus.DONE))
        val private = dao.insert(call(200).copy(contactName = "Lékař", phoneNumber = "+420777333444", transcriptStatus = StepStatus.DONE, localOnly = true))
        val nameless = dao.insert(call(100).copy(contactName = "Jan", otherCallers = "Eva\nPetr"))
        assertEquals(listOf(public), dao.findTranscribedPublic().map { it.id })
        assertEquals("Eva\nPetr", dao.contacts().single { it.id == nameless }.otherCallers)
        assertEquals(listOf(public, nameless), dao.observeForPerson(public, "Jan", hasPhone = false).first().map { it.id })
        assertEquals(listOf(public, private, nameless), dao.observeForPerson(public, "Jan", hasPhone = true).first().map { it.id })
        assertEquals(listOf(nameless), dao.observeForPerson(nameless, null, hasPhone = false).first().map { it.id })
    }

    @Test
    fun recordingSavesOtherCallers() = runTest {
        val id = dao.insert(call(1, CallStatus.FINALIZING))
        assertEquals(1, dao.update(dao.getById(id)!!.withAlsoCalled(listOf("Jan Novák", "+420777123456"))))
        assertEquals(listOf("Jan Novák", "+420777123456"), dao.getById(id)!!.alsoCalled)
    }

    @Test
    fun recordingCannotOverwriteFavoriteEvenWithStaleSnapshot() = runTest {
        val id = dao.insert(call(1, CallStatus.FINALIZING))
        val stale = dao.getById(id)!!
        dao.toggleFavorite(id)
        val marked = dao.getById(id)!!
        assertTrue(marked.favorite)
        assertEquals(1, dao.update(stale.copy(status = CallStatus.RECORDED)))
        assertEquals(marked.copy(status = CallStatus.RECORDED), dao.getById(id))
        dao.toggleFavorite(id)
        dao.update(marked.copy(errorMessage = "chyba"))
        assertEquals(stale.copy(errorMessage = "chyba"), dao.getById(id))
    }

    @Test
    fun insertReturnsId() = runTest {
        assertTrue(dao.insert(call(1)) > 0)
    }

    @Test
    fun observeAllNewestFirst() = runTest {
        dao.insert(call(100)); dao.insert(call(300)); dao.insert(call(200))
        assertEquals(listOf(300L, 200L, 100L), dao.observeAll().first().map { it.startedAt })
    }

    @Test
    fun findByStatusFilters() = runTest {
        dao.insert(call(1, CallStatus.RECORDING))
        dao.insert(call(2, CallStatus.FINALIZING))
        dao.insert(call(3, CallStatus.RECORDED))
        val found = dao.findByStatus(CallStatus.RECORDING, CallStatus.FINALIZING).map { it.startedAt }.toSet()
        assertEquals(setOf(1L, 2L), found)
    }

    @Test
    fun roundTripEnumsAndNulls() = runTest {
        val original = CallEntity(
            startedAt = 5, endedAt = null, durationSec = null, phoneNumber = null, contactName = null,
            direction = CallDirection.OUTGOING, wavPath = "/x.wav", audioPath = null,
            audioSource = AudioSourceOption.UNPROCESSED, speakerMethod = SpeakerMethod.DIALER_CLICK,
            speakerApplied = true, status = CallStatus.FAILED, errorMessage = "chyba",
            silentWarning = true, levelsCsv = "-40,-50",
        )
        val id = dao.insert(original)
        assertEquals(original.copy(id = id), dao.getById(id))
        assertEquals(original.copy(id = id), dao.observeById(id).first())
    }
}
