package jp.androidmodmanager.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [ImportedFile::class, ModMetadata::class],
    version = 2,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun importedFileDao(): ImportedFileDao

    companion object {
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """CREATE TABLE IF NOT EXISTS `mod_metadata` (
                        `fileId` TEXT NOT NULL,
                        `analyzedAt` INTEGER NOT NULL,
                        `detectedFormat` TEXT NOT NULL,
                        `modName` TEXT,
                        `version` TEXT,
                        `author` TEXT,
                        `gameVersion` TEXT,
                        `loader` TEXT,
                        `architecture` TEXT,
                        `managedAssembly` INTEGER,
                        `manifestPath` TEXT,
                        `detectedComponents` TEXT NOT NULL,
                        `warnings` TEXT NOT NULL,
                        PRIMARY KEY(`fileId`),
                        FOREIGN KEY(`fileId`) REFERENCES `imported_files`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )""".trimIndent()
                )
                database.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_mod_metadata_fileId` ON `mod_metadata` (`fileId`)")
            }
        }

        @Volatile
        private var instance: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                "mod_manager.db"
            ).addMigrations(MIGRATION_1_2).build().also { instance = it }
        }
    }
}
