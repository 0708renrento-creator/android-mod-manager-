package jp.androidmodmanager.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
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

    @Update
    suspend fun update(file: ImportedFile)

    @Delete
    suspend fun delete(file: ImportedFile)

    @Query("SELECT * FROM mod_metadata ORDER BY analyzedAt DESC")
    fun observeMetadata(): Flow<List<ModMetadata>>

    @Query("SELECT * FROM mod_metadata WHERE fileId = :fileId LIMIT 1")
    suspend fun findMetadata(fileId: String): ModMetadata?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveMetadata(metadata: ModMetadata)
}
