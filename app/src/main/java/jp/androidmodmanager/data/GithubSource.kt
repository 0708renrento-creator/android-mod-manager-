package jp.androidmodmanager.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "github_sources")
data class GithubSource(
    @PrimaryKey val fullName: String,
    val owner: String,
    val repository: String,
    val isPrivate: Boolean,
    val addedAt: Long,
    @ColumnInfo(defaultValue = "0") val lastCheckedAt: Long = 0L,
    val latestReleaseId: Long? = null,
    val latestTag: String? = null,
    val latestReleaseName: String? = null,
    val latestPublishedAt: String? = null,
    val latestHtmlUrl: String? = null,
    val latestReleaseJson: String? = null,
    @ColumnInfo(defaultValue = "0") val updateAvailable: Boolean = false,
    val lastError: String? = null,
    @ColumnInfo(defaultValue = "0") val autoCacheEnabled: Boolean = false
)
