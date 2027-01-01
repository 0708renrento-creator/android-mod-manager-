package jp.androidmodmanager.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "imported_files",
    indices = [Index(value = ["sha256"], unique = true)]
)
data class ImportedFile(
    @PrimaryKey val id: String,
    val displayName: String,
    val storedPath: String,
    val mimeType: String?,
    val sizeBytes: Long,
    val sha256: String,
    val importedAt: Long,
    val fileType: String,
    val extractedPath: String? = null
)
