package jp.androidmodmanager.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "mod_metadata",
    foreignKeys = [
        ForeignKey(
            entity = ImportedFile::class,
            parentColumns = ["id"],
            childColumns = ["fileId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["fileId"], unique = true)]
)
data class ModMetadata(
    @PrimaryKey val fileId: String,
    val analyzedAt: Long,
    val detectedFormat: String,
    val modName: String?,
    val version: String?,
    val author: String?,
    val gameVersion: String?,
    val loader: String?,
    val architecture: String?,
    val managedAssembly: Boolean?,
    val manifestPath: String?,
    val detectedComponents: String,
    val warnings: String,
    val modId: String? = null,
    @ColumnInfo(defaultValue = "'[]'") val dependenciesJson: String = "[]"
)
