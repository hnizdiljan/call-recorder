package cz.hnizdil.callrecorder.ui.calls

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cz.hnizdil.callrecorder.data.AppDatabase
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.PhraseEntity
import cz.hnizdil.callrecorder.data.SummaryEntity
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CallSearchTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
        .allowMainThreadQueries().build()
    private val search = CallSearch(db.transcriptDao(), db.summaryDao())

    @After fun close() = db.close()

    private suspend fun call(name: String?, number: String?, said: String, title: String? = null): Long {
        val id = db.callDao().insert(
            CallEntity(
                startedAt = 1, contactName = name, phoneNumber = number, status = CallStatus.RECORDED,
                audioSource = AudioSourceOption.VOICE_RECOGNITION, speakerMethod = SpeakerMethod.OFF,
            ),
        )
        db.transcriptDao().replace(id, listOf(PhraseEntity(callId = id, speaker = 0, isMe = true, startMs = 0, durationMs = 1, text = said)))
        if (title != null) db.summaryDao().replace(id, db.transcriptDao().getPhrases(id), SummaryEntity(id, title, "Domluva na úterý.", emptyList()), emptyList(), emptyList())
        return id
    }
    private suspend fun find(text: String) = search.find(text, db.callDao().observeAll().first())

    @Test
    fun wordsMayComeFromNameSummaryAndTranscript() = runTest {
        val petr = call("Petr Malý", "+420777123456", "Pošlu fotku jednotky.", "Servis klimatizace")
        call("Petr Novák", null, "Ahoj")
        assertEquals(setOf(petr), find("petr fotku"))
        assertEquals(setOf(petr), find("KLIMA uterý malý"))
        assertEquals(emptySet<Long>(), find("petr nabídka"))
    }

    @Test
    fun numberIsFoundWithAndWithoutSpaces() = runTest {
        val id = call(null, "+420777123456", "x")
        call(null, "+420603000000", "x")
        for (text in listOf("777123", "777 123 456", "+420 777")) assertEquals(text, setOf(id), find(text))
    }

    /** Částka z hovoru se nesmí ztratit jen proto, že ji náhodou má v sobě i něčí číslo. */
    @Test
    fun numberInsideTranscriptIsFoundToo() = runTest {
        val said = call("Petr", null, "Bude to stát 500 korun.")
        val number = call(null, "+420500111222", "x")
        assertEquals(setOf(said, number), find("500"))
    }

    @Test
    fun emptyQueryIsNoFilter() = runTest { assertEquals(null, find(" * ")) }

    @Test
    fun searchesKeyPointsAndListRowsViaSummaryFts() = runTest {
        val id = call("Eva", "+420602111222", "Dobře.", "Pojištění")
        db.summaryDao().replace(
            id,
            db.transcriptDao().getPhrases(id),
            SummaryEntity(id, "Pojištění auta", "Shrnutí.", listOf("Spěchá do pátku", "15 000 Kč")),
            emptyList(),
            emptyList(),
        )
        val rows = db.callDao().observeList().first()
        assertEquals(setOf(id), search.find("patku eva", rows))
        assertEquals(setOf(id), search.find("pojisteni 15", rows))
    }
}
