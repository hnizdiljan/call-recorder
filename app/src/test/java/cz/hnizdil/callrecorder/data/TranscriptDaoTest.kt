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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TranscriptDaoTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
        .allowMainThreadQueries().build()
    private val calls = db.callDao()
    private val dao = db.transcriptDao()

    @After fun close() = db.close()

    private suspend fun insertCall(original: String? = null) = calls.insert(
        CallEntity(
            startedAt = 1, audioSource = AudioSourceOption.VOICE_RECOGNITION, speakerMethod = SpeakerMethod.OFF,
            status = CallStatus.RECORDED, originalPath = original,
        ),
    )

    private fun phrase(callId: Long, startMs: Long, text: String, isMe: Boolean = true) =
        PhraseEntity(callId = callId, speaker = 0, isMe = isMe, startMs = startMs, durationMs = 500, text = text)

    @Test
    fun replaceSwapsOldPhrasesAndMarksDone() = runTest {
        val id = insertCall()
        dao.replace(id, listOf(phrase(id, 0, "staré")))
        dao.setStatus(id, StepStatus.RUNNING, null)
        assertTrue(dao.replace(id, listOf(phrase(id, 900, "druhá"), phrase(id, 100, "první"))))
        assertEquals(listOf("první", "druhá"), dao.observePhrases(id).first().map { it.text })
        assertEquals(StepStatus.DONE, calls.getById(id)!!.transcriptStatus)
    }

    @Test
    fun replaceForDeletedCallWritesNothing() = runTest {
        assertEquals(false, dao.replace(99, listOf(phrase(99, 0, "x"))))
        assertTrue(dao.observePhrases(99).first().isEmpty())
    }

    @Test
    fun deletingCallDeletesPhrases() = runTest {
        val id = insertCall()
        dao.replace(id, listOf(phrase(id, 0, "x")))
        calls.delete(calls.getById(id)!!)
        assertTrue(dao.observePhrases(id).first().isEmpty())
    }

    @Test
    fun swapSpeakersFlipsSides() = runTest {
        val id = insertCall(); val other = insertCall()
        calls.update(calls.getById(id)!!.copy(durationSec = 40))
        dao.replace(id, listOf(phrase(id, 0, "a", isMe = true).copy(durationMs = 10_000), phrase(id, 20_000, "b", isMe = false).copy(durationMs = 10_000)))
        dao.replace(other, listOf(phrase(other, 0, "c", isMe = true)))
        assertEquals("0-250|500-750", calls.getById(id)!!.strip)
        dao.swapSpeakers(id, summarize = true)
        assertEquals(listOf(false, true), dao.observePhrases(id).first().map { it.isMe })
        assertEquals("500-750|0-250", calls.getById(id)!!.strip)
        assertEquals(listOf(true), dao.observePhrases(other).first().map { it.isMe })
    }

    @Test
    fun swapSpeakersHandlesOneSidedStripAndExplicitStrip() = runTest {
        val id = insertCall()
        dao.replace(id, listOf(phrase(id, 0, "jen já", isMe = true)), strip = "0-250|")
        assertEquals("0-250|", calls.getById(id)!!.strip)
        dao.swapSpeakers(id, summarize = false)
        assertEquals("|0-250", calls.getById(id)!!.strip)
        dao.swapSpeakers(id, summarize = false)
        assertEquals("0-250|", calls.getById(id)!!.strip)
    }

    @Test
    fun swapSpeakersKeepsDirectChannelStripConsistentWithDetail() = runTest {
        val id = insertCall()
        calls.update(calls.getById(id)!!.copy(micMode = cz.hnizdil.callrecorder.settings.MicMode.DIRECT))
        dao.replace(id, listOf(phrase(id, 0, "přímý", isMe = true)), strip = "0-250|500-750")
        dao.swapSpeakers(id, summarize = false)
        assertEquals("0-250|500-750", calls.getById(id)!!.strip)
    }

    @Test
    fun countOldAudioMatchesFindOldAudio() = runTest {
        val old = calls.insert(
            CallEntity(
                startedAt = 10, audioPath = "/old.m4a", status = CallStatus.RECORDED,
                transcriptStatus = StepStatus.DONE, backupStatus = StepStatus.DONE,
                audioSource = AudioSourceOption.MIC, speakerMethod = SpeakerMethod.OFF,
            ),
        )
        dao.insertPhrases(listOf(phrase(old, 0, "ano")))
        assertEquals(dao.findOldAudio(100, backedUpOnly = false).size, dao.countOldAudio(100, backedUpOnly = false))
        assertEquals(1, dao.countOldAudio(100, backedUpOnly = true))
        assertEquals(0, dao.countOldAudio(5, backedUpOnly = false))
    }

    @Test
    fun claimForAutoOnlyOnce() = runTest {
        val id = insertCall()
        assertEquals(1, dao.claimForAuto(id))
        assertEquals(0, dao.claimForAuto(id))
        assertEquals(listOf(id), dao.findCallIds(StepStatus.QUEUED))
    }

    @Test
    fun statusKeepsErrorAndClearOriginalForgetsBackup() = runTest {
        val id = insertCall(original = "/a.flac")
        dao.setStatus(id, StepStatus.FAILED, "chyba")
        dao.clearOriginal(id)
        val call = calls.getById(id)!!
        assertEquals("chyba", call.transcriptError)
        assertNull(call.originalPath)
    }
}
