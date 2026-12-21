package cz.hnizdil.callrecorder.data

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.AutoMigrationSpec
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        CallEntity::class, PhraseEntity::class, SummaryEntity::class, TaskEntity::class,
        PhraseFts::class, SummaryFts::class, ContactRule::class,
    ],
    version = 8,
    autoMigrations = [
        AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4),
        AutoMigration(from = 4, to = 5, spec = FillSearch::class), AutoMigration(from = 5, to = 6),
        AutoMigration(from = 6, to = 7),
    ],
)
@TypeConverters(ListConverter::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun callDao(): CallDao
    abstract fun transcriptDao(): TranscriptDao
    abstract fun summaryDao(): SummaryDao
    abstract fun backupDao(): BackupDao
    abstract fun contactRuleDao(): ContactRuleDao

    companion object {
        /**
         * Ruční migrace 7→8: nemění tabulky přestavbou, takže zachová `sqlite_sequence`
         * (nový hovor nemůže zdědit ID smazaného hovoru s čekající úlohou WorkManageru)
         * a doplní proužky po jednom hovoru bez držení celého archivu v paměti.
         */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `calls` ADD COLUMN `strip` TEXT")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_calls_startedAt` ON `calls` (`startedAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_calls_status` ON `calls` (`status`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_calls_transcriptStatus` ON `calls` (`transcriptStatus`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_calls_summaryStatus` ON `calls` (`summaryStatus`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_calls_backupStatus` ON `calls` (`backupStatus`)")
                db.execSQL("DROP INDEX IF EXISTS `index_phrases_callId`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_phrases_callId_startMs` ON `phrases` (`callId`, `startMs`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_tasks_done_callId` ON `tasks` (`done`, `callId`)")
                db.execSQL(
                    "CREATE VIRTUAL TABLE IF NOT EXISTS `summaries_fts` USING FTS4(" +
                        "`title` TEXT NOT NULL, `summary` TEXT NOT NULL, `keyPoints` TEXT NOT NULL, " +
                        "tokenize=unicode61, content=`summaries`)",
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_summaries_fts_BEFORE_UPDATE " +
                        "BEFORE UPDATE ON `summaries` BEGIN DELETE FROM `summaries_fts` WHERE `docid`=OLD.`rowid`; END",
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_summaries_fts_BEFORE_DELETE " +
                        "BEFORE DELETE ON `summaries` BEGIN DELETE FROM `summaries_fts` WHERE `docid`=OLD.`rowid`; END",
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_summaries_fts_AFTER_UPDATE " +
                        "AFTER UPDATE ON `summaries` BEGIN INSERT INTO `summaries_fts`(`docid`, `title`, `summary`, `keyPoints`) " +
                        "VALUES (NEW.`rowid`, NEW.`title`, NEW.`summary`, NEW.`keyPoints`); END",
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_summaries_fts_AFTER_INSERT " +
                        "AFTER INSERT ON `summaries` BEGIN INSERT INTO `summaries_fts`(`docid`, `title`, `summary`, `keyPoints`) " +
                        "VALUES (NEW.`rowid`, NEW.`title`, NEW.`summary`, NEW.`keyPoints`); END",
                )
                db.execSQL("INSERT INTO `summaries_fts`(`summaries_fts`) VALUES('rebuild')")
                backfillStrips(db)
            }
        }

        private fun backfillStrips(db: SupportSQLiteDatabase) {
            db.compileStatement("UPDATE `calls` SET `strip` = ? WHERE `id` = ?").use { stmt ->
                db.query(
                    "SELECT p.callId, c.durationSec, p.startMs, p.durationMs, p.isMe " +
                        "FROM phrases p JOIN calls c ON c.id = p.callId " +
                        "WHERE c.durationSec > 0 ORDER BY p.callId, p.startMs, p.id",
                ).use { cursor ->
                    var currentCallId = -1L
                    var currentDurationMs = 0L
                    val segments = mutableListOf<SpeechSegment>()
                    fun flush() {
                        if (currentCallId < 0 || segments.isEmpty()) return
                        stmt.clearBindings()
                        stmt.bindString(1, encodeOverviewStrip(segments, currentDurationMs))
                        stmt.bindLong(2, currentCallId)
                        stmt.executeUpdateDelete()
                        segments.clear()
                    }
                    while (cursor.moveToNext()) {
                        val callId = cursor.getLong(0)
                        if (callId != currentCallId) {
                            flush()
                            currentCallId = callId
                            currentDurationMs = cursor.getInt(1) * 1000L
                        }
                        segments += SpeechSegment(cursor.getLong(2), cursor.getLong(3), cursor.getInt(4) != 0)
                    }
                    flush()
                }
            }
        }
    }
}

/** Přepisy vzniklé před hledáním se do něj doplní najednou. */
class FillSearch : AutoMigrationSpec {
    override fun onPostMigrate(db: SupportSQLiteDatabase) =
        db.execSQL("INSERT INTO phrases_fts(phrases_fts) VALUES('rebuild')")
}
