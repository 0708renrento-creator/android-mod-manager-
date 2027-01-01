package jp.androidmodmanager.data

import androidx.room.Entity

/**
 * Records assets already imported from a specific GitHub release.
 * This remains as download history even when the user later removes the imported file.
 */
@Entity(
    tableName = "github_asset_downloads",
    primaryKeys = ["sourceRepository", "releaseTag", "assetId"]
)
data class GithubAssetDownload(
    val sourceRepository: String,
    val releaseTag: String,
    val assetId: Long,
    val assetName: String,
    val sizeBytes: Long,
    val sha256: String,
    val integrityVerified: Boolean,
    val importedFileId: String,
    val downloadedAt: Long
)

data class GithubAutoCacheResult(
    val downloadedCount: Int = 0,
    val duplicateCount: Int = 0,
    val skippedCount: Int = 0,
    val downloadedBytes: Long = 0L
)

/**
 * Conservative opt-in policy for background caching.
 * Only digest-published ZIP packages are eligible; no binary is ever executed.
 */
object GithubAutoCachePolicy {
    const val MAX_ASSET_BYTES = 200L * 1024L * 1024L
    const val MAX_BYTES_PER_RUN = 400L * 1024L * 1024L
    const val MAX_TOTAL_CACHE_BYTES = 1024L * 1024L * 1024L
    const val MAX_ASSETS_PER_RUN = 3

    fun isEligible(asset: GithubReleaseAsset): Boolean {
        val expectedDigest = asset.digest
            ?.takeIf { it.startsWith("sha256:", ignoreCase = true) }
            ?.substringAfter(':')
        return asset.name.lowercase().endsWith(".zip") &&
            asset.sizeBytes in 1L..MAX_ASSET_BYTES &&
            expectedDigest?.matches(Regex("[a-fA-F0-9]{64}")) == true
    }

    fun canDownload(
        asset: GithubReleaseAsset,
        downloadedCount: Int,
        bytesThisRun: Long,
        totalCachedBytes: Long
    ): Boolean {
        if (!isEligible(asset)) return false
        if (downloadedCount >= MAX_ASSETS_PER_RUN) return false
        if (bytesThisRun + asset.sizeBytes > MAX_BYTES_PER_RUN) return false
        if (totalCachedBytes + asset.sizeBytes > MAX_TOTAL_CACHE_BYTES) return false
        return true
    }
}
