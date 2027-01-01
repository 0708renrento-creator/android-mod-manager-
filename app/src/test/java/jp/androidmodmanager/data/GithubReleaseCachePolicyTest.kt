package jp.androidmodmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GithubReleaseCachePolicyTest {
    private fun source(isPrivate: Boolean) = GithubSource(
        fullName = "owner/repo",
        owner = "owner",
        repository = "repo",
        isPrivate = isPrivate,
        addedAt = 1L,
        latestReleaseId = 42L,
        latestTag = "v1.2.3",
        latestReleaseName = "Stable 1.2.3",
        latestPublishedAt = "2027-01-01T00:00:00Z",
        latestHtmlUrl = "https://github.com/owner/repo/releases/tag/v1.2.3",
        latestReleaseJson = """{"id":42,"tag_name":"v1.2.3"}""",
        updateAvailable = true,
        autoCacheEnabled = true
    )

    @Test
    fun privateRepositoryNotFoundPreservesLastKnownRelease() {
        val original = source(isPrivate = true)
        val updated = GithubReleaseCachePolicy.noLatestRelease(original, 99L)
        assertEquals(42L, updated.latestReleaseId)
        assertEquals("v1.2.3", updated.latestTag)
        assertEquals(original.latestReleaseJson, updated.latestReleaseJson)
        assertTrue(updated.updateAvailable)
        assertTrue(updated.autoCacheEnabled)
        assertEquals(99L, updated.lastCheckedAt)
        assertTrue(updated.lastError?.contains("前回取得した情報は保持") == true)
    }

    @Test
    fun publicRepositoryWithoutStableReleaseClearsStaleRelease() {
        val updated = GithubReleaseCachePolicy.noLatestRelease(source(isPrivate = false), 99L)
        assertNull(updated.latestReleaseId)
        assertNull(updated.latestTag)
        assertNull(updated.latestReleaseJson)
        assertEquals(false, updated.updateAvailable)
        assertNull(updated.lastError)
    }
}
