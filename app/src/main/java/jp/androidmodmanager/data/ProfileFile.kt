package jp.androidmodmanager.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

@Entity(
    tableName = "profile_files",
    primaryKeys = ["profileId", "fileId"],
    foreignKeys = [
        ForeignKey(
            entity = ModProfile::class,
            parentColumns = ["id"],
            childColumns = ["profileId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = ImportedFile::class,
            parentColumns = ["id"],
            childColumns = ["fileId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["profileId"]), Index(value = ["fileId"])]
)
data class ProfileFile(
    val profileId: String,
    val fileId: String,
    val addedAt: Long
)
