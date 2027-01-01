package jp.androidmodmanager.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GithubApiClientTest {
    @Test fun acceptsOwnerRepositoryNames() {
        assertTrue(GithubRepositoryName.isValid("owner/repository"))
        assertTrue(GithubRepositoryName.isValid("owner/repository.git"))
        assertEquals("owner", GithubRepositoryName.parse("owner/repository")?.first)
    }

    @Test fun rejectsPathInjectionAndMalformedNames() {
        assertFalse(GithubRepositoryName.isValid("../owner/repository"))
        assertFalse(GithubRepositoryName.isValid("owner/repo/extra"))
        assertFalse(GithubRepositoryName.isValid("https://github.com/owner/repo"))
        assertFalse(GithubRepositoryName.isValid("owner/../repo"))
    }

    @Test fun parsesFormalReleaseAndAssetDigest() {
        val json = JSONObject(
            """
            {
              "id": 42, "tag_name": "v1.2.0", "name": "Release 1.2.0",
              "draft": false, "prerelease": false,
              "published_at": "2027-01-01T00:00:00Z",
              "html_url": "https://github.com/owner/repo/releases/tag/v1.2.0",
              "body": "Stable",
              "assets": [{
                "id": 77, "name": "mod.zip", "size": 123,
                "content_type": "application/zip",
                "browser_download_url": "https://github.com/owner/repo/releases/download/v1.2.0/mod.zip",
                "digest": "sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
              }]
            }
            """.trimIndent()
        )
        val release = GithubReleaseParser.parse(json)
        assertNotNull(release)
        assertEquals("v1.2.0", release?.tagName)
        assertEquals(1, release?.assets?.size)
        assertTrue(release?.assets?.first()?.digest?.startsWith("sha256:") == true)
    }

    @Test fun rejectsDraftAndPrerelease() {
        val draft = JSONObject("""{"id":1,"tag_name":"v1","draft":true,"html_url":"https://github.com/a/b"}""")
        val prerelease = JSONObject("""{"id":1,"tag_name":"v1","prerelease":true,"html_url":"https://github.com/a/b"}""")
        assertNull(GithubReleaseParser.parse(draft))
        assertNull(GithubReleaseParser.parse(prerelease))
    }

    @Test fun digestMustMatchExactly() {
        val hash = "a".repeat(64)
        assertTrue(GithubReleaseParser.digestMatches("sha256:" + hash, hash))
        assertFalse(GithubReleaseParser.digestMatches("sha256:" + "b".repeat(64), hash))
        assertFalse(GithubReleaseParser.digestMatches(null, hash))
    }

    @Test fun rejectsNonHttpsReleaseUrls() {
        val json = JSONObject("""{"id":1,"tag_name":"v1","html_url":"http://github.com/a/b","draft":false,"prerelease":false}""")
        assertNull(GithubReleaseParser.parse(json))
    }
}
