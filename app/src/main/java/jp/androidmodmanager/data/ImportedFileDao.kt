package jp.androidmodmanager.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ImportedFileDao {
    @Query("SELECT * FROM imported_files ORDER BY importedAt DESC")
    fun observeAll(): Flow<List<ImportedFile>>

    @Query("SELECT * FROM imported_files WHERE sha256 = :hash LIMIT 1")
    suspend fun findByHash(hash: String): ImportedFile?

    @Query("SELECT * FROM imported_files WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): ImportedFile?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(file: ImportedFile)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(file: ImportedFile): Long

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAll(files: List<ImportedFile>)

    @Update
    suspend fun update(file: ImportedFile)

    @Delete
    suspend fun delete(file: ImportedFile)

    @Delete
    suspend fun deleteAll(files: List<ImportedFile>)

    @Query("SELECT * FROM mod_metadata ORDER BY analyzedAt DESC")
    fun observeMetadata(): Flow<List<ModMetadata>>

    @Query("SELECT * FROM mod_metadata WHERE fileId = :fileId LIMIT 1")
    suspend fun findMetadata(fileId: String): ModMetadata?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveMetadata(metadata: ModMetadata)

    @Query("SELECT * FROM mod_profiles ORDER BY isActive DESC, updatedAt DESC")
    fun observeProfiles(): Flow<List<ModProfile>>

    @Query("SELECT * FROM mod_profiles WHERE id = :profileId LIMIT 1")
    suspend fun findProfile(profileId: String): ModProfile?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertProfile(profile: ModProfile)

    @Update
    suspend fun updateProfile(profile: ModProfile)

    @Delete
    suspend fun deleteProfile(profile: ModProfile)

    @Query("UPDATE mod_profiles SET isActive = 0")
    suspend fun clearActiveProfiles()

    @Query("UPDATE mod_profiles SET isActive = 1, updatedAt = :updatedAt WHERE id = :profileId")
    suspend fun markProfileActive(profileId: String, updatedAt: Long)

    @Query("SELECT fileId FROM profile_files WHERE profileId = :profileId ORDER BY addedAt DESC")
    fun observeProfileFileIds(profileId: String): Flow<List<String>>

    @Query("SELECT * FROM profile_files WHERE profileId = :profileId ORDER BY addedAt DESC")
    suspend fun getProfileFiles(profileId: String): List<ProfileFile>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addProfileFile(profileFile: ProfileFile)

    @Query("DELETE FROM profile_files WHERE profileId = :profileId AND fileId = :fileId")
    suspend fun removeProfileFile(profileId: String, fileId: String)

    @Query("SELECT * FROM github_sources ORDER BY addedAt DESC")
    fun observeGithubSources(): Flow<List<GithubSource>>

    @Query("SELECT * FROM github_sources ORDER BY addedAt DESC")
    suspend fun getGithubSources(): List<GithubSource>

    @Query("SELECT * FROM github_sources WHERE fullName = :fullName LIMIT 1")
    suspend fun findGithubSource(fullName: String): GithubSource?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertGithubSource(source: GithubSource)

    @Update
    suspend fun updateGithubSource(source: GithubSource)

    @Query("DELETE FROM github_sources WHERE fullName = :fullName")
    suspend fun deleteGithubSource(fullName: String)

    @Query("""
        SELECT * FROM github_asset_downloads
        WHERE sourceRepository = :sourceRepository
          AND releaseTag = :releaseTag
          AND assetId = :assetId
        LIMIT 1
    """)
    suspend fun findGithubAssetDownload(
        sourceRepository: String,
        releaseTag: String,
        assetId: Long
    ): GithubAssetDownload?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertGithubAssetDownload(download: GithubAssetDownload)

    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM imported_files WHERE origin = 'github_release'")
    suspend fun getGithubImportedBytes(): Long

    @Transaction
    suspend fun insertImportedFileWithGithubDownload(
        file: ImportedFile,
        download: GithubAssetDownload
    ): Long {
        val rowId = insertIfAbsent(file)
        if (rowId != -1L) upsertGithubAssetDownload(download)
        return rowId
    }

    @Transaction
    suspend fun repairImportedFileWithGithubDownload(
        file: ImportedFile,
        download: GithubAssetDownload
    ) {
        update(file)
        upsertGithubAssetDownload(download)
    }
}
