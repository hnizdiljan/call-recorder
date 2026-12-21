package cz.hnizdil.callrecorder.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import cz.hnizdil.callrecorder.ui.onlyMyVoice
import cz.hnizdil.callrecorder.ui.qualityWarning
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

    @Test
    fun observeListProjectsLightFieldsAndPreservesWarnings() = runTest {
        val normal = dao.insert(
            call(100).copy(
                levelsCsv = "-20,-25,-30",
                micDetail = "vstup bottom; builtin_mic_1 bottom kanály [0:2, 1:2]",
                strip = "0-250|500-750",
            ),
        )
        val btSilent = dao.insert(
            call(200).copy(
                silentWarning = true,
                levelsCsv = "-68,-64,-72,-55,-70,-69",
                micDetail = "vstup XX:XX:XX:XX:12:34; My Car XX:XX:XX:XX:12:34 kanály [0:1]",
            ),
        )
        val rows = dao.observeList().first().associateBy { it.id }
        assertNull("nehlučný hovor nenačítá levelsCsv", rows.getValue(normal).silentLevelsCsv)
        assertEquals("0-250|500-750", rows.getValue(normal).strip)
        assertFalse(rows.getValue(normal).onlyMyVoice)

        val btRow = rows.getValue(btSilent)
        assertEquals("-68,-64,-72,-55,-70,-69", btRow.silentLevelsCsv)
        assertEquals(24, btRow.micInput!!.length)
        assertTrue(btRow.onlyMyVoice)
        assertEquals("Hovor přes Bluetooth, v nahrávce jste slyšet jen vy", btRow.qualityWarning)
    }

    @Test
    fun targetedQueriesFilterTranscribedPublicAndContactRefs() = runTest {
        val publicDone = dao.insert(call(300).copy(contactName = "Jan", phoneNumber = "+420777111222", transcriptStatus = StepStatus.DONE))
        dao.insert(call(200).copy(contactName = "Lékař", phoneNumber = "+420777333444", transcriptStatus = StepStatus.DONE, localOnly = true))
        dao.insert(call(100).copy(contactName = "Petr", transcriptStatus = StepStatus.NONE))

        assertEquals(listOf(publicDone), dao.findTranscribedPublic().map { it.id })
        assertEquals(3, dao.listForContactRules().size)
        assertEquals(listOf(publicDone), dao.findForCaller("Jan", hasPhone = false).map { it.id })
    }
}
