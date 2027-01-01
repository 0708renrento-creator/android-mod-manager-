package jp.androidmodmanager.data

/**
 * A private repository's latest-release endpoint can return 404 when access is unavailable.
 * Keep the last successful release snapshot rather than treating that response as "no releases".
 */
object GithubReleaseCachePolicy {
    fun noLatestRelease(source: GithubSource, checkedAt: Long): GithubSource {
        if (source.isPrivate) {
            return source.copy(
                lastCheckedAt = checkedAt,
                lastError = "最新リリースを確認できませんでした。トークンの権限、または正式リリースの有無を確認してください。前回取得した情報は保持しています。"
            )
        }
        return source.copy(
            lastCheckedAt = checkedAt,
            latestReleaseId = null,
            latestTag = null,
            latestReleaseName = null,
            latestPublishedAt = null,
            latestHtmlUrl = null,
            latestReleaseJson = null,
            lastError = null,
            updateAvailable = false
        )
    }
}
