package cz.hnizdil.callrecorder.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import cz.hnizdil.callrecorder.settings.SummaryService
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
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
class MigrationTest {
    /** Údaje o dalších lidech a souhlasu z verze 8 převod na oblíbené nesmí ztratit. */
    @Test
    fun upgradeFromEightKeepsPrivacyColumns() = runTest {
        val call = upgradeFrom(8, listOf("UPDATE calls SET otherCallers = 'Jan Novák', audioTo = 'AZURE', localOnly = 1 WHERE id = 3"))
        assertEquals(listOf("Jan Novák"), call.alsoCalled)
        assertEquals(cz.hnizdil.callrecorder.settings.TranscriptService.AZURE, call.audioTo)
        assertTrue(call.localOnly)
        assertFalse(call.favorite)
    }

    /** Souhlas daný před volbou OpenAI platil pro Azure a jinam text nepustí. */
    @Test
    fun upgradeFromTenKeepsApprovalForAzureOnly() = runTest {
        val call = upgradeFrom(10, listOf("UPDATE calls SET localOnly = 1, sendApproved = 1, favorite = 1 WHERE id = 3"))
        assertTrue(call.favorite)
        assertTrue(call.mayRead(SummaryService.AZURE))
        assertFalse(call.mayRead(SummaryService.OPENAI))
    }

    @Test
    fun upgradeFromSevenPreservesRecordingAndStartsUnmarked() = runTest {
        val call = upgradeFrom(7, listOf("UPDATE calls SET app = 'org.example.dialer' WHERE id = 3"))
        assertEquals("org.example.dialer", call.app)
        assertFalse(call.favorite)
        assertEquals(3L, call.id)
        assertEquals("/a.m4a", call.audioPath)
        assertEquals(CallStatus.RECORDED, call.status)
    }

    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** Založí databázi starší verze podle uloženého schématu a vrátí hovor 3 po převodu. */
    private suspend fun upgradeFrom(version: Int, extra: List<String> = emptyList(), check: suspend (AppDatabase) -> Unit = {}): CallEntity {
        val file = context.getDatabasePath("migration.db").apply { parentFile!!.mkdirs(); delete() }
        val schema = JSONObject(File("schemas/cz.hnizdil.callrecorder.data.AppDatabase/$version.json").readText()).getJSONObject("database")
        val tables = schema.getJSONArray("entities").let { all ->
            (0 until all.length()).map(all::getJSONObject)
        }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            for (table in tables) {
                val name = table.getString("tableName")
                db.execSQL(table.getString("createSql").replace("\${TABLE_NAME}", name))
                val indices = table.optJSONArray("indices")
                for (i in 0 until (indices?.length() ?: 0)) {
                    db.execSQL(indices!!.getJSONObject(i).getString("createSql").replace("\${TABLE_NAME}", name))
                }
                val triggers = table.optJSONArray("contentSyncTriggers")
                for (i in 0 until (triggers?.length() ?: 0)) db.execSQL(triggers!!.getString(i))
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            db.execSQL(
                "INSERT INTO calls (id, startedAt, direction, audioPath, audioSource, speakerMethod, speakerApplied, status, silentWarning) " +
                    "VALUES (3, 1000, 'OUTGOING', '/a.m4a', 'CAMCORDER', 'AUDIO_MANAGER', 0, 'RECORDED', 1)",
            )
            extra.forEach(db::execSQL)
            db.version = version
        }
        val database = Room.databaseBuilder(context, AppDatabase::class.java, "migration.db").addMigrations(AppDatabase.MIGRATION_9_10).build()
        check(database)
        return database.callDao().getById(3)!!.also { database.close() }
    }

    private val summary = "INSERT INTO summaries (callId, title, summary, keyPoints) VALUES (3, 'Servis klimatizace', 'Domluva na úterý.', '12 000 Kč\nPoslat fakturu')"

    /** Shrnutí z doby před indexem se musí dát najít a po převodu se index dál udržuje. */
    @Test
    fun version9SummariesAreSearchable() = runTest {
        val extra = listOf(summary, "UPDATE calls SET favorite = 1, otherCallers = 'Eva', localOnly = 1, levelsCsv = '-20,-30' WHERE id = 3")
        val call = upgradeFrom(9, extra) { db ->
            val dao = db.summaryDao()
            for (word in listOf("klima", "utery", "faktur")) assertEquals(word, listOf(3L), dao.searchCalls(ftsQuery(word)!!))
            dao.insertSummary(SummaryEntity(3, "Nový název", "Jiný obsah.", emptyList()))
            assertEquals(emptyList<Long>(), dao.searchCalls(ftsQuery("klima")!!))
            assertEquals(listOf(3L), dao.searchCalls(ftsQuery("nazev")!!))
        }
        assertTrue(call.favorite)
        assertEquals(listOf("Eva"), call.alsoCalled)
        assertTrue(call.localOnly)
        assertEquals("-20,-30", call.levelsCsv)
    }

    /** Nový hovor nesmí dostat číslo smazaného, na který ještě může čekat naplánovaná úloha. */
    @Test
    fun upgradeKeepsCallNumbering() = runTest {
        val extra = listOf(
            "INSERT INTO calls (id, startedAt, direction, audioSource, speakerMethod, speakerApplied, status, silentWarning) " +
                "VALUES (9, 2000, 'INCOMING', 'MIC', 'OFF', 0, 'RECORDED', 0)",
            "DELETE FROM calls WHERE id = 9",
        )
        upgradeFrom(9, extra) { db ->
            val next = CallEntity(startedAt = 3000, audioSource = AudioSourceOption.MIC, speakerMethod = SpeakerMethod.OFF, status = CallStatus.RECORDED)
            assertEquals(10L, db.callDao().insert(next))
        }
    }

    @Test
    fun version1CallsSurviveUpgrade() = runTest {
        val call = upgradeFrom(1)
        assertEquals("/a.m4a", call.audioPath)
        assertEquals(AudioSourceOption.CAMCORDER, call.audioSource)
        assertEquals(SpeakerMethod.AUDIO_MANAGER, call.speakerMethod)
        assertNull(call.originalPath)
        assertNull(call.micMode)
        assertFalse(call.headsetWarning)
    }

    @Test
    fun version2CallsHaveNoTranscript() = runTest {
        val call = upgradeFrom(2)
        assertEquals("/a.m4a", call.audioPath)
        assertEquals(StepStatus.NONE, call.transcriptStatus)
        assertNull(call.transcriptError)
    }

    @Test
    fun version3CallsHaveNoSummary() = runTest {
        val call = upgradeFrom(3)
        assertEquals(StepStatus.NONE, call.summaryStatus)
        assertNull(call.summaryError)
    }

    /** Přepisy z doby před hledáním se do něj musí doplnit při převodu. */
    @Test
    fun version4TranscriptsAreSearchable() = runTest {
        val phrase = "INSERT INTO phrases (callId, isMe, startMs, durationMs, text, correctedText, uncertain) VALUES (3, 1, 0, 900, 'Pošlu nabídku.', NULL, 0)"
        val call = upgradeFrom(4, listOf(phrase)) { db ->
            assertEquals(listOf(3L), db.transcriptDao().searchCalls(ftsQuery("nabidku")!!))
            assertEquals("Pošlu nabídku.", db.transcriptDao().getPhrases(3).single().text)
        }
        assertEquals(StepStatus.NONE, call.backupStatus)
        assertNull(call.backupError)
    }

    @Test
    fun version5TasksHaveNoTimeAndCallsStayPublic() = runTest {
        val task = "INSERT INTO tasks (callId, text, owner, due, done) VALUES (3, 'Poslat fotku', 'ME', '2026-12-21', 0)"
        val call = upgradeFrom(5, listOf(task)) { db ->
            val stored = db.summaryDao().observeTasks(3).first().single()
            assertEquals("2026-12-21", stored.due)
            assertNull(stored.time)
            assertEquals(emptyList<ContactRule>(), db.contactRuleDao().all())
        }
        assertFalse(call.localOnly)
    }

    /** Dřívější souhlas neříkal, komu zvuk odejde; po převodu se aplikace zeptá znovu. */
    @Test
    fun version7ApprovalDoesNotCoverAudio() = runTest {
        val call = upgradeFrom(7, listOf("UPDATE calls SET localOnly = 1, sendApproved = 1"))
        assertEquals(true, call.sendApproved)
        assertNull(call.audioTo)
        assertNull(call.otherCallers)
    }
}
