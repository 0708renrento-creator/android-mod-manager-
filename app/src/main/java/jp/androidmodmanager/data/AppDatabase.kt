package jp.androidmodmanager.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [ImportedFile::class, ModMetadata::class, ModProfile::class, ProfileFile::class],
    version = 4,
    exportSchema = true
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

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """CREATE TABLE IF NOT EXISTS `mod_profiles` (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `isActive` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )""".trimIndent()
                )
                database.execSQL(
                    """CREATE TABLE IF NOT EXISTS `profile_files` (
                        `profileId` TEXT NOT NULL,
                        `fileId` TEXT NOT NULL,
                        `addedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`profileId`, `fileId`),
                        FOREIGN KEY(`profileId`) REFERENCES `mod_profiles`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`fileId`) REFERENCES `imported_files`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )""".trimIndent()
                )
                database.execSQL("CREATE INDEX IF NOT EXISTS `index_profile_files_profileId` ON `profile_files` (`profileId`)")
                database.execSQL("CREATE INDEX IF NOT EXISTS `index_profile_files_fileId` ON `profile_files` (`fileId`)")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE `mod_metadata` ADD COLUMN `modId` TEXT")
                database.execSQL("ALTER TABLE `mod_metadata` ADD COLUMN `dependenciesJson` TEXT NOT NULL DEFAULT '[]'")
            }
        }

        @Volatile
        private var instance: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                "mod_manager.db"
            ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4).build().also { instance = it }
        }
    }
}
