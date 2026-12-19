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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SearchTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
        .allowMainThreadQueries().build()
    private val transcripts = db.transcriptDao()

    @After fun close() = db.close()

    private suspend fun callWith(vararg texts: String): Long {
        val id = db.callDao().insert(
            CallEntity(
                startedAt = 1, audioPath = "/a.m4a", status = CallStatus.RECORDED,
                audioSource = AudioSourceOption.VOICE_RECOGNITION, speakerMethod = SpeakerMethod.OFF,
            ),
        )
        transcripts.replace(id, texts.mapIndexed { i, t -> PhraseEntity(callId = id, speaker = i % 2, isMe = i % 2 == 0, startMs = i * 1000L, durationMs = 800, text = t) })
        return id
    }

    private suspend fun search(text: String) = transcripts.searchCalls(ftsQuery(text)!!)

    @Test
    fun findsWordsWithoutCaseAndAccents() = runTest {
        val id = callWith("Přijedu v úterý.", "Dobře, těším se.")
        callWith("Něco jiného")
        assertEquals(listOf(id), search("UTERY"))
        assertEquals(listOf(id), search("těš"))
        assertEquals(emptyList<Long>(), search("středa"))
    }

    @Test
    fun allWordsMustMatch() = runTest {
        val id = callWith("Pošlu nabídku v pátek")
        callWith("Pošlu fakturu")
        assertEquals(listOf(id), search("pošlu nabídku"))
    }

    @Test
    fun correctedTextIsFound() = runTest {
        val id = callWith("Je to bez dépéhá")
        val phrase = transcripts.getPhrases(id).single()
        db.summaryDao().correct(phrase.id, "Je to bez DPH", false)
        assertEquals(listOf(id), search("dph"))
    }

    @Test
    fun deletedCallIsNotFound() = runTest {
        val id = callWith("Tajemství")
        db.callDao().delete(db.callDao().getById(id)!!)
        assertEquals(emptyList<Long>(), search("tajemství"))
    }

    @Test
    fun specialCharactersAreOnlyText() = runTest {
        val id = callWith("Cena or nic")
        for (text in listOf("\"cena\"", "cena*", "cena OR", "-cena", "text:cena NOT", "ce(na")) {
            ftsQuery(text)?.let { transcripts.searchCalls(it) }
        }
        assertEquals(listOf(id), search("cena OR nic"))
        assertNull(ftsQuery(" \"* "))
        assertNull(ftsQuery(""))
    }

    @Test
    fun segmentsAreOrderedByTime() = runTest {
        val id = callWith("a", "b")
        assertEquals(listOf(SpeechSegment(0, 800, true), SpeechSegment(1000, 800, false)), transcripts.observeSegments(id).first())
    }

    @Test
    fun foldingDropsAccentsAndCase() = assertEquals("prilis zlutoucky kun", foldForSearch("Příliš ŽLUŤOUČKÝ kůň"))
}
