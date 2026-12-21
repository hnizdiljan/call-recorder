package cz.hnizdil.callrecorder.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MigrationTest {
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
                if (indices != null) {
                    for (i in 0 until indices.length()) {
                        db.execSQL(indices.getJSONObject(i).getString("createSql").replace("\${TABLE_NAME}", name))
                    }
                }
                val triggers = table.optJSONArray("contentSyncTriggers")
                if (triggers != null) {
                    for (i in 0 until triggers.length()) db.execSQL(triggers.getString(i))
                }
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
        val database = Room.databaseBuilder(context, AppDatabase::class.java, "migration.db")
            .addMigrations(AppDatabase.MIGRATION_7_8)
            .build()
        check(database)
        return database.callDao().getById(3)!!.also { database.close() }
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

    @Test
    fun version7UpgradesIndexesSummaryFtsAndStrips() = runTest {
        val extra = listOf(
            "UPDATE calls SET durationSec = 40 WHERE id = 3",
            "INSERT INTO calls (id, startedAt, direction, audioPath, audioSource, speakerMethod, speakerApplied, status, silentWarning) " +
                "VALUES (4, 2000, 'INCOMING', '/b.m4a', 'MIC', 'OFF', 0, 'RECORDED', 0)",
            "INSERT INTO phrases (callId, isMe, startMs, durationMs, text, correctedText, uncertain) VALUES (3, 1, 0, 10000, 'Dobrý den.', NULL, 0)",
            "INSERT INTO phrases (callId, isMe, startMs, durationMs, text, correctedText, uncertain) VALUES (3, 0, 20000, 10000, 'Na shledanou.', NULL, 0)",
            "INSERT INTO phrases (callId, isMe, startMs, durationMs, text, correctedText, uncertain) VALUES (4, 1, 0, 1000, 'Bez délky.', NULL, 0)",
            "INSERT INTO summaries (callId, title, summary, keyPoints) VALUES (3, 'Servis klimatizace', 'Domluva na úterý.', '12 000 Kč\nPoslat fakturu')",
        )
        val call = upgradeFrom(7, extra) { db ->
            val indexes = mutableSetOf<String>()
            db.openHelper.readableDatabase.query("SELECT name FROM sqlite_master WHERE type = 'index' AND name NOT LIKE 'sqlite_%'").use { c ->
                while (c.moveToNext()) indexes += c.getString(0)
            }
            for (expected in listOf(
                "index_calls_startedAt", "index_calls_status", "index_calls_transcriptStatus",
                "index_calls_summaryStatus", "index_calls_backupStatus",
                "index_phrases_callId_startMs", "index_tasks_callId", "index_tasks_done_callId",
            )) {
                assertTrue("chybí index $expected", expected in indexes)
            }
            assertFalse("starý index phrases(callId) měl zmizet", "index_phrases_callId" in indexes)

            assertEquals(listOf(3L), db.summaryDao().searchCalls(ftsQuery("klima")!!))
            assertEquals(listOf(3L), db.summaryDao().searchCalls(ftsQuery("utery")!!))
            assertEquals(listOf(3L), db.summaryDao().searchCalls(ftsQuery("faktur")!!))

            val callWithoutDuration = db.callDao().getById(4)!!
            assertNull(callWithoutDuration.strip)
        }
        assertNotNull(call.strip)
        assertEquals("0-250|500-750", call.strip)
    }

    /** Migrace 7→8 nesmí přestavbou tabulky ztratit `sqlite_sequence`, jinak by nový hovor zdědil ID smazaného. */
    @Test
    fun version7To8PreservesAutoincrementSequenceAfterDelete() = runTest {
        val extra = listOf(
            "INSERT INTO calls (id, startedAt, direction, audioPath, audioSource, speakerMethod, speakerApplied, status, silentWarning) " +
                "VALUES (4, 2000, 'INCOMING', '/b.m4a', 'MIC', 'OFF', 0, 'RECORDED', 0)",
            "DELETE FROM calls WHERE id = 4",
        )
        upgradeFrom(7, extra) { db ->
            val nextId = db.callDao().insert(
                CallEntity(
                    startedAt = 3000, direction = CallDirection.OUTGOING,
                    audioSource = AudioSourceOption.MIC, speakerMethod = SpeakerMethod.OFF, status = CallStatus.RECORDED,
                ),
            )
            assertEquals(5L, nextId)
        }
    }
}
