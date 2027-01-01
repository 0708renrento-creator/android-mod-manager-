package jp.androidmodmanager.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "mod_profiles")
data class ModProfile(
    @PrimaryKey val id: String,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
    val isActive: Boolean
)
