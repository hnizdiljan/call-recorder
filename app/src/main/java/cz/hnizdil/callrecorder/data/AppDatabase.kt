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
        PhraseFts::class, SummaryFts::class, ContactRule::class, ContactSuggestion::class, RefusedContact::class,
    ],
    version = 12,
    autoMigrations = [
        AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4),
        AutoMigration(from = 4, to = 5, spec = FillSearch::class), AutoMigration(from = 5, to = 6),
        AutoMigration(from = 6, to = 7), AutoMigration(from = 7, to = 8),
        AutoMigration(from = 8, to = 9), AutoMigration(from = 10, to = 11), AutoMigration(from = 11, to = 12),
    ],
)
@TypeConverters(ListConverter::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun callDao(): CallDao
    abstract fun transcriptDao(): TranscriptDao
    abstract fun summaryDao(): SummaryDao
    abstract fun backupDao(): BackupDao
    abstract fun contactRuleDao(): ContactRuleDao
    abstract fun contactSuggestionDao(): ContactSuggestionDao

    companion object {
        const val NAME = "call-recorder.db"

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
                // Spouštěče, které hledání aktualizují, založí Room po převodu sám.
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
