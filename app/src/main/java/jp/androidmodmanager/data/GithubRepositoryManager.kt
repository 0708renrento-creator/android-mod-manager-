package jp.androidmodmanager.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

data class GithubDownloadResult(
    val file: ImportedFile,
    val verified: Boolean,
    val sha256: String,
    val wasDuplicate: Boolean
)

class GithubRepositoryManager(
    private val context: Context,
    private val dao: ImportedFileDao,
    private val api: GithubApiClient = GithubApiClient(),
    private val tokenVault: GithubTokenVault = GithubTokenVault(context)
) {
    fun observeSources(): Flow<List<GithubSource>> = dao.observeGithubSources()
    fun hasToken(): Boolean = tokenVault.hasToken()
    fun saveToken(token: String) = tokenVault.saveToken(token)
    fun clearToken() = tokenVault.clearToken()

    fun cachedRelease(source: GithubSource): GithubRelease? =
        source.latestReleaseJson?.let(GithubReleaseParser::parse)

    suspend fun setAutoCacheEnabled(fullName: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        val source = dao.findGithubSource(fullName) ?: error("登録済みリポジトリが見つかりません。")
        dao.updateGithubSource(source.copy(autoCacheEnabled = enabled))
    }

    suspend fun addRepository(fullName: String): GithubSource = withContext(Dispatchers.IO) {
        val parts = GithubRepositoryName.parse(fullName)
            ?: error("owner/repository の形式で入力してください。")
        val remote = api.getRepository(parts.first + "/" + parts.second, tokenVault.readToken())
        val existing = dao.findGithubSource(remote.fullName)
        val source = existing ?: GithubSource(
            fullName = remote.fullName,
            owner = remote.owner,
            repository = remote.repository,
            isPrivate = remote.isPrivate,
            addedAt = System.currentTimeMillis()
        )
        dao.upsertGithubSource(source)
        refreshRepository(remote.fullName)
    }

    suspend fun refreshRepository(fullName: String): GithubSource = withContext(Dispatchers.IO) {
        val source = dao.findGithubSource(fullName) ?: error("登録済みリポジトリが見つかりません。")
        try {
            val release = api.getLatestStableRelease(source.fullName, tokenVault.readToken())
            val changed = source.latestTag != null && release != null && release.tagName != source.latestTag
            val updated = if (release == null) {
                source.copy(
                    lastCheckedAt = System.currentTimeMillis(),
                    latestReleaseId = null,
                    latestTag = null,
                    latestReleaseName = null,
                    latestPublishedAt = null,
                    latestHtmlUrl = null,
                    latestReleaseJson = null,
                    lastError = null,
                    updateAvailable = false
                )
            } else {
                source.copy(
                    lastCheckedAt = System.currentTimeMillis(),
                    latestReleaseId = release.id,
                    latestTag = release.tagName,
                    latestReleaseName = release.name,
                    latestPublishedAt = release.publishedAt,
                    latestHtmlUrl = release.htmlUrl,
                    latestReleaseJson = release.rawJson,
                    updateAvailable = source.updateAvailable || (source.latestTag != null && changed),
                    lastError = null
                )
            }
            dao.upsertGithubSource(updated)
            updated
        } catch (error: Exception) {
            val updated = source.copy(
                lastCheckedAt = System.currentTimeMillis(),
                lastError = (error.message ?: "不明なエラー").take(300)
            )
            dao.upsertGithubSource(updated)
            updated
        }
    }

    suspend fun autoCacheLatestReleaseAssets(fullName: String): GithubAutoCacheResult =
        withContext(Dispatchers.IO) {
            val source = dao.findGithubSource(fullName)
                ?: error("登録済みリポジトリが見つかりません。")
            if (!source.autoCacheEnabled) return@withContext GithubAutoCacheResult()
            val release = cachedRelease(source)
                ?: return@withContext GithubAutoCacheResult()
            var downloadedCount = 0
            var duplicateCount = 0
            var skippedCount = 0
            var attemptedCount = 0
            var attemptedBytes = 0L
            var newlyStoredBytes = 0L
            var totalCachedBytes = dao.getGithubImportedBytes()

            for (asset in release.assets) {
                if (!GithubAutoCachePolicy.isEligible(asset)) {
                    skippedCount++
                    continue
                }
                if (dao.findGithubAssetDownload(source.fullName, release.tagName, asset.id) != null) {
                    continue
                }
                if (!GithubAutoCachePolicy.canDownload(
                        asset,
                        attemptedCount,
                        attemptedBytes,
                        totalCachedBytes
                    )
                ) {
                    skippedCount++
                    continue
                }
                attemptedCount++
                attemptedBytes += asset.sizeBytes
                val result = try {
                    importReleaseAsset(source, release, asset)
                } catch (_: Exception) {
                    skippedCount++
                    continue
                }
                if (result.wasDuplicate) {
                    duplicateCount++
                } else {
                    downloadedCount++
                    newlyStoredBytes += asset.sizeBytes
                    totalCachedBytes = dao.getGithubImportedBytes()
                }
            }
            GithubAutoCacheResult(
                downloadedCount = downloadedCount,
                duplicateCount = duplicateCount,
                skippedCount = skippedCount,
                downloadedBytes = newlyStoredBytes
            )
        }

    suspend fun acknowledgeUpdate(fullName: String) = withContext(Dispatchers.IO) {
        val source = dao.findGithubSource(fullName) ?: return@withContext
        dao.updateGithubSource(source.copy(updateAvailable = false))
    }

    suspend fun removeRepository(fullName: String) = withContext(Dispatchers.IO) {
        dao.deleteGithubSource(fullName)
    }

    suspend fun importReleaseAsset(
        source: GithubSource,
        release: GithubRelease,
        asset: GithubReleaseAsset
    ): GithubDownloadResult = withContext(Dispatchers.IO) {
        require(dao.findGithubSource(source.fullName) != null) { "リポジトリ登録が解除されています。" }
        require(asset.sizeBytes in 1L..MAX_ASSET_BYTES) {
            "配布ファイルが空か、サイズ上限（1GB）を超えています。"
        }

        val cached = dao.findGithubAssetDownload(source.fullName, release.tagName, asset.id)
        if (cached != null) {
            val cachedFile = dao.findById(cached.importedFileId)
            if (cachedFile != null && File(cachedFile.storedPath).isFile) {
                return@withContext GithubDownloadResult(
                    cachedFile,
                    cached.integrityVerified,
                    cached.sha256,
                    true
                )
            }
        }

        val importDir = File(context.filesDir, "imports").apply {
            check(mkdirs() || isDirectory) { "保存先フォルダーを作成できません。" }
        }
        val id = UUID.randomUUID().toString()
        val safeName = asset.name.replace(Regex("[\\p{Cntrl}/\\\\]"), "_")
            .trim().take(180).ifBlank { "github_asset" }
        val extension = safeName.substringAfterLast('.', "").lowercase()
            .takeIf { it.matches(Regex("[a-z0-9]{1,12}")) }
        val storedName = id + (extension?.let { ".$it" } ?: "")
        val tempFile = File(importDir, "$id.github.part")
        val finalFile = File(importDir, storedName)

        try {
            val verification = api.downloadReleaseAsset(
                fullName = source.fullName,
                asset = asset,
                token = tokenVault.readToken(),
                destination = tempFile
            )
            val cacheRecordBase = GithubAssetDownload(
                sourceRepository = source.fullName,
                releaseTag = release.tagName,
                assetId = asset.id,
                assetName = safeName,
                sizeBytes = asset.sizeBytes,
                sha256 = verification.sha256,
                integrityVerified = verification.verifiedAgainstGitHubDigest,
                importedFileId = id,
                downloadedAt = System.currentTimeMillis()
            )
            val duplicate = dao.findByHash(verification.sha256)
            if (duplicate != null) {
                if (File(duplicate.storedPath).isFile) {
                    tempFile.delete()
                    dao.upsertGithubAssetDownload(cacheRecordBase.copy(importedFileId = duplicate.id))
                    return@withContext GithubDownloadResult(
                        duplicate,
                        verification.verifiedAgainstGitHubDigest,
                        verification.sha256,
                        true
                    )
                }
                check(tempFile.renameTo(finalFile)) { "不足している保存ファイルを復元できませんでした。" }
                val repaired = duplicate.copy(storedPath = finalFile.absolutePath)
                dao.repairImportedFileWithGithubDownload(
                    repaired,
                    cacheRecordBase.copy(importedFileId = duplicate.id)
                )
                return@withContext GithubDownloadResult(
                    repaired,
                    verification.verifiedAgainstGitHubDigest,
                    verification.sha256,
                    true
                )
            }
            check(tempFile.renameTo(finalFile)) { "ダウンロードしたファイルを保存できませんでした。" }
            val fileType = when (extension) {
                "zip" -> "ZIP"
                "apk" -> "APK"
                "dll" -> "DLL"
                "json" -> "JSON"
                "xml" -> "XML"
                "7z", "rar" -> "ARCHIVE"
                else -> "FILE"
            }
            val record = ImportedFile(
                id = id,
                displayName = safeName,
                storedPath = finalFile.absolutePath,
                mimeType = asset.contentType.takeIf { it.isNotBlank() },
                sizeBytes = asset.sizeBytes,
                sha256 = verification.sha256,
                importedAt = System.currentTimeMillis(),
                fileType = fileType,
                origin = "github_release",
                sourceRepository = source.fullName,
                sourceReleaseTag = release.tagName,
                integrityVerified = verification.verifiedAgainstGitHubDigest
            )
            val inserted = dao.insertImportedFileWithGithubDownload(record, cacheRecordBase)
            if (inserted == -1L) {
                finalFile.delete()
                val raceDuplicate = dao.findByHash(verification.sha256)
                    ?: error("重複ファイルの登録状態を確認できませんでした。")
                dao.upsertGithubAssetDownload(cacheRecordBase.copy(importedFileId = raceDuplicate.id))
                return@withContext GithubDownloadResult(
                    raceDuplicate,
                    verification.verifiedAgainstGitHubDigest,
                    verification.sha256,
                    true
                )
            }
            GithubDownloadResult(record, verification.verifiedAgainstGitHubDigest, verification.sha256, false)
        } catch (error: Throwable) {
            tempFile.delete()
            finalFile.delete()
            throw error
        }
    }

    companion object {
        private const val MAX_ASSET_BYTES = 1024L * 1024L * 1024L
    }
}
