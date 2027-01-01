package jp.androidmodmanager.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GithubAutoCachePolicyTest {
    private fun asset(
        name: String = "mod.zip",
        sizeBytes: Long = 1024L,
        digest: String? = "sha256:" + "a".repeat(64)
    ) = GithubReleaseAsset(
        id = 1L,
        name = name,
        sizeBytes = sizeBytes,
        contentType = "application/zip",
        downloadUrl = "https://github.com/owner/repo/releases/download/v1/mod.zip",
        digest = digest
    )

    @Test
    fun onlyDigestVerifiedZipFilesAreEligible() {
        assertTrue(GithubAutoCachePolicy.isEligible(asset()))
        assertFalse(GithubAutoCachePolicy.isEligible(asset(digest = null)))
        assertFalse(GithubAutoCachePolicy.isEligible(asset(name = "mod.dll")))
        assertFalse(GithubAutoCachePolicy.isEligible(asset(name = "mod.zip.exe")))
    }

    @Test
    fun invalidDigestAndEmptyOrOversizedAssetsAreRejected() {
        assertFalse(GithubAutoCachePolicy.isEligible(asset(digest = "sha256:not-a-hash")))
        assertFalse(GithubAutoCachePolicy.isEligible(asset(sizeBytes = 0L)))
        assertFalse(
            GithubAutoCachePolicy.isEligible(
                asset(sizeBytes = GithubAutoCachePolicy.MAX_ASSET_BYTES + 1L)
            )
        )
    }

    @Test
    fun perRunCountAndByteLimitsAreEnforced() {
        val valid = asset(sizeBytes = 150L * 1024L * 1024L)
        assertTrue(GithubAutoCachePolicy.canDownload(valid, 0, 0L, 0L))
        assertFalse(
            GithubAutoCachePolicy.canDownload(
                valid,
                GithubAutoCachePolicy.MAX_ASSETS_PER_RUN,
                0L,
                0L
            )
        )
        assertFalse(
            GithubAutoCachePolicy.canDownload(
                valid,
                0,
                GithubAutoCachePolicy.MAX_BYTES_PER_RUN - valid.sizeBytes + 1L,
                0L
            )
        )
        assertFalse(
            GithubAutoCachePolicy.canDownload(
                valid,
                0,
                0L,
                GithubAutoCachePolicy.MAX_TOTAL_CACHE_BYTES - valid.sizeBytes + 1L
            )
        )
    }
}
