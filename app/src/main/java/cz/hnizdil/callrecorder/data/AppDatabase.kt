package cz.hnizdil.callrecorder.data

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [CallEntity::class, PhraseEntity::class, SummaryEntity::class, TaskEntity::class, PhraseFts::class, ContactRule::class],
    version = 9,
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
}

/** Přepisy vzniklé před hledáním se do něj doplní najednou. */
class FillSearch : AutoMigrationSpec {
    override fun onPostMigrate(db: SupportSQLiteDatabase) =
        db.execSQL("INSERT INTO phrases_fts(phrases_fts) VALUES('rebuild')")
}
