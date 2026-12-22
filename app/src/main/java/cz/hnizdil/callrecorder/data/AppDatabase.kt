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
    version = 10,
    autoMigrations = [
        AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4),
        AutoMigration(from = 4, to = 5, spec = FillSearch::class), AutoMigration(from = 5, to = 6),
        AutoMigration(from = 6, to = 7), AutoMigration(from = 7, to = 8),
        AutoMigration(from = 8, to = 9),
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
         * Indexy a hledání ve shrnutích. Ručně, protože automatický převod by tabulky přestavěl: přišly by o počítadlo
         * a nový hovor by mohl dostat číslo smazaného, na který ještě čeká naplánovaná úloha.
         */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (column in listOf("startedAt", "status", "transcriptStatus", "summaryStatus", "backupStatus")) {
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_calls_$column` ON `calls` (`$column`)")
                }
                db.execSQL("DROP INDEX IF EXISTS `index_phrases_callId`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_phrases_callId_startMs` ON `phrases` (`callId`, `startMs`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_tasks_done_callId` ON `tasks` (`done`, `callId`)")
                db.execSQL(
                    "CREATE VIRTUAL TABLE IF NOT EXISTS `summaries_fts` USING FTS4(" +
                        "`title` TEXT NOT NULL, `summary` TEXT NOT NULL, `keyPoints` TEXT NOT NULL, tokenize=unicode61, content=`summaries`)",
                )
                // Stejné spouštěče si Room zakládá sám u nové databáze; bez nich by se hledání po převodu neaktualizovalo.
                val sync = "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_summaries_fts_"
                val remove = "BEGIN DELETE FROM `summaries_fts` WHERE `docid`=OLD.`rowid`; END"
                val add = "BEGIN INSERT INTO `summaries_fts`(`docid`, `title`, `summary`, `keyPoints`) " +
                    "VALUES (NEW.`rowid`, NEW.`title`, NEW.`summary`, NEW.`keyPoints`); END"
                db.execSQL("${sync}BEFORE_UPDATE BEFORE UPDATE ON `summaries` $remove")
                db.execSQL("${sync}BEFORE_DELETE BEFORE DELETE ON `summaries` $remove")
                db.execSQL("${sync}AFTER_UPDATE AFTER UPDATE ON `summaries` $add")
                db.execSQL("${sync}AFTER_INSERT AFTER INSERT ON `summaries` $add")
                db.execSQL("INSERT INTO `summaries_fts`(`summaries_fts`) VALUES('rebuild')")
            }
        }
    }
}

/** Přepisy vzniklé před hledáním se do něj doplní najednou. */
class FillSearch : AutoMigrationSpec {
    override fun onPostMigrate(db: SupportSQLiteDatabase) =
        db.execSQL("INSERT INTO phrases_fts(phrases_fts) VALUES('rebuild')")
}
