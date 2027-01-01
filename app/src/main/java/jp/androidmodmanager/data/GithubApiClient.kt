package jp.androidmodmanager.data

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

data class GithubRepositoryInfo(val fullName: String, val owner: String, val repository: String, val isPrivate: Boolean)
data class GithubReleaseAsset(
    val id: Long,
    val name: String,
    val sizeBytes: Long,
    val contentType: String,
    val downloadUrl: String,
    val digest: String?
)
data class GithubRelease(
    val id: Long,
    val tagName: String,
    val name: String,
    val publishedAt: String?,
    val htmlUrl: String,
    val body: String,
    val assets: List<GithubReleaseAsset>,
    val rawJson: String
)
data class GithubDownloadVerification(val sha256: String, val verifiedAgainstGitHubDigest: Boolean)

object GithubRepositoryName {
    private val pattern = Regex("^([A-Za-z0-9](?:[A-Za-z0-9-]{0,38}))/([A-Za-z0-9_.-]{1,100})$")
    fun parse(value: String): Pair<String, String>? {
        val match = pattern.matchEntire(value.trim().removeSuffix(".git")) ?: return null
        val owner = match.groupValues[1]
        val repository = match.groupValues[2]
        if (repository.startsWith(".") || repository.endsWith(".") || repository.contains("..")) return null
        return owner to repository
    }
    fun isValid(value: String): Boolean = parse(value) != null
}

object GithubReleaseParser {
    fun parse(raw: String): GithubRelease? = try { parse(JSONObject(raw)) } catch (_: Exception) { null }

    fun parse(json: JSONObject): GithubRelease? {
        if (json.optBoolean("draft", false) || json.optBoolean("prerelease", false)) return null
        val id = json.optLong("id", -1L)
        val tag = json.optString("tag_name").trim()
        val htmlUrl = json.optString("html_url")
        if (id <= 0L || tag.isBlank() || !isSafeHttpsUrl(htmlUrl)) return null
        val assetsJson = json.optJSONArray("assets") ?: JSONArray()
        val assets = buildList {
            for (index in 0 until minOf(assetsJson.length(), MAX_ASSETS)) {
                val asset = assetsJson.optJSONObject(index) ?: continue
                val assetId = asset.optLong("id", -1L)
                val name = asset.optString("name").trim()
                val url = asset.optString("browser_download_url")
                val size = asset.optLong("size", -1L)
                if (assetId <= 0L || name.isBlank() || size < 0L || !isSafeHttpsUrl(url)) continue
                add(
                    GithubReleaseAsset(
                        id = assetId,
                        name = name.take(180),
                        sizeBytes = size,
                        contentType = asset.optString("content_type", "application/octet-stream"),
                        downloadUrl = url,
                        digest = asset.optString("digest").takeIf { it.startsWith("sha256:", true) }
                    )
                )
            }
        }
        return GithubRelease(
            id = id,
            tagName = tag.take(150),
            name = json.optString("name", tag).take(200),
            publishedAt = json.optString("published_at").takeIf { it.isNotBlank() && it != "null" },
            htmlUrl = htmlUrl,
            body = json.optString("body").take(MAX_RELEASE_BODY),
            assets = assets,
            rawJson = json.toString()
        )
    }

    fun digestMatches(expectedDigest: String?, actualSha256: String): Boolean {
        if (expectedDigest.isNullOrBlank()) return false
        val expected = expectedDigest.removePrefix("sha256:").lowercase(Locale.ROOT)
        return expected.matches(Regex("[a-f0-9]{64}")) && expected == actualSha256.lowercase(Locale.ROOT)
    }

    private fun isSafeHttpsUrl(value: String): Boolean = try {
        val parsed = URL(value)
        parsed.protocol == "https" && parsed.host.isNotBlank()
    } catch (_: Exception) { false }

    private const val MAX_ASSETS = 100
    private const val MAX_RELEASE_BODY = 20_000
}

class GithubApiException(val httpStatus: Int, message: String) : Exception(message)

class GithubApiClient {
    fun getRepository(fullName: String, token: String?): GithubRepositoryInfo {
        val (owner, repository) = GithubRepositoryName.parse(fullName)
            ?: error("リポジトリ名は owner/repository の形式で入力してください。")
        val url = apiUrl("/repos/" + Uri.encode(owner) + "/" + Uri.encode(repository))
        val json = JSONObject(requestText(url, token, ACCEPT_JSON))
        val responseOwner = json.optJSONObject("owner")?.optString("login").orEmpty()
        val responseName = json.optString("name")
        val responseFullName = json.optString("full_name")
        require(responseOwner.isNotBlank() && responseName.isNotBlank() && responseFullName.isNotBlank()) {
            "GitHubからリポジトリ情報を取得できませんでした。"
        }
        return GithubRepositoryInfo(responseFullName, responseOwner, responseName, json.optBoolean("private", false))
    }

    /** GitHub's latest-release endpoint omits drafts and prereleases. */
    fun getLatestStableRelease(fullName: String, token: String?): GithubRelease? {
        val (owner, repository) = GithubRepositoryName.parse(fullName)
            ?: error("リポジトリ名が正しくありません。")
        val url = apiUrl("/repos/" + Uri.encode(owner) + "/" + Uri.encode(repository) + "/releases/latest")
        val body = try {
            requestText(url, token, ACCEPT_JSON)
        } catch (error: GithubApiException) {
            if (error.httpStatus == 404) return null
            throw error
        }
        return GithubReleaseParser.parse(body)
            ?: throw IllegalStateException("正式リリースの応答形式を確認できませんでした。")
    }

    fun downloadReleaseAsset(
        fullName: String,
        asset: GithubReleaseAsset,
        token: String?,
        destination: File
    ): GithubDownloadVerification {
        val (owner, repository) = GithubRepositoryName.parse(fullName)
            ?: error("リポジトリ名が正しくありません。")
        require(asset.sizeBytes in 1L..MAX_ASSET_BYTES) {
            "配布ファイルが空か、サイズ上限（1GB）を超えています。"
        }
        val apiAssetUrl = apiUrl(
            "/repos/" + Uri.encode(owner) + "/" + Uri.encode(repository) + "/releases/assets/" + asset.id
        )
        val connection = openAssetConnection(apiAssetUrl, token)
        try {
            val status = connection.responseCode
            if (status !in 200..299) {
                throw GithubApiException(status, "GitHub配布ファイルの取得に失敗しました（HTTP $status）。")
            }
            val declaredLength = connection.getHeaderFieldLong("Content-Length", -1L)
            if (declaredLength > MAX_ASSET_BYTES) error("配布ファイルが1GBの上限を超えています。")

            val digest = MessageDigest.getInstance("SHA-256")
            var count = 0L
            destination.parentFile?.let { parent ->
                check(parent.mkdirs() || parent.isDirectory) { "一時保存先を作成できません。" }
            }
            BufferedInputStream(connection.inputStream).use { input ->
                FileOutputStream(destination).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        count += read
                        require(count <= MAX_ASSET_BYTES && count <= asset.sizeBytes) {
                            "実ファイルサイズがGitHub登録値または上限を超えています。"
                        }
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                    }
                    output.fd.sync()
                }
            }
            require(count == asset.sizeBytes) { "ファイルサイズがGitHub登録値と一致しません。" }
            val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
            val verified = if (asset.digest != null) {
                require(GithubReleaseParser.digestMatches(asset.digest, actualHash)) {
                    "SHA-256がGitHub公表値と一致しません。ファイルを保存しませんでした。"
                }
                true
            } else false
            return GithubDownloadVerification(actualHash, verified)
        } catch (error: Throwable) {
            destination.delete()
            throw error
        } finally {
            connection.disconnect()
        }
    }

    private fun requestText(url: String, token: String?, accept: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.instanceFollowRedirects = false
        connection.requestMethod = "GET"
        connection.setRequestProperty("Accept", accept)
        connection.setRequestProperty("X-GitHub-Api-Version", API_VERSION)
        connection.setRequestProperty("User-Agent", USER_AGENT)
        token?.takeIf(String::isNotBlank)?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
        try {
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.use { readLimited(it, MAX_JSON_BYTES) }.orEmpty()
            if (status !in 200..299) {
                val message = runCatching { JSONObject(body).optString("message") }.getOrNull()
                throw GithubApiException(
                    status,
                    message?.takeIf(String::isNotBlank) ?: "GitHub APIに接続できませんでした（HTTP $status）。"
                )
            }
            return body
        } finally {
            connection.disconnect()
        }
    }

    /** Only api.github.com receives Authorization. Redirect destinations never receive the token. */
    private fun openAssetConnection(apiAssetUrl: String, token: String?): HttpURLConnection {
        var currentUrl = URL(apiAssetUrl)
        var authorization = token
        for (redirectCount in 0..MAX_REDIRECTS) {
            val connection = currentUrl.openConnection() as HttpURLConnection
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.instanceFollowRedirects = false
            connection.requestMethod = "GET"
            connection.setRequestProperty("Accept", ACCEPT_BINARY)
            connection.setRequestProperty("X-GitHub-Api-Version", API_VERSION)
            connection.setRequestProperty("User-Agent", USER_AGENT)
            authorization?.takeIf(String::isNotBlank)?.let {
                connection.setRequestProperty("Authorization", "Bearer $it")
            }
            val status = connection.responseCode
            if (status in REDIRECT_CODES) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                require(!location.isNullOrBlank()) { "GitHubのダウンロード先がありません。" }
                val next = URL(currentUrl, location)
                require(isAllowedAssetHost(next)) { "許可されていないホストへのリダイレクトを拒否しました。" }
                require(redirectCount < MAX_REDIRECTS) { "リダイレクト回数が上限を超えました。" }
                currentUrl = next
                authorization = null
            } else {
                return connection
            }
        }
        error("配布ファイルのリダイレクトに失敗しました。")
    }

    private fun isAllowedAssetHost(url: URL): Boolean {
        if (url.protocol != "https") return false
        val host = url.host.lowercase(Locale.ROOT)
        return host == "github.com" ||
            host == "release-assets.githubusercontent.com" ||
            host == "objects.githubusercontent.com" ||
            host.endsWith(".githubusercontent.com")
    }

    private fun apiUrl(path: String) = "https://api.github.com$path"

    private fun readLimited(input: java.io.InputStream, limit: Int): String {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            total += read
            require(total <= limit) { "GitHub APIの応答が大きすぎます。" }
            output.write(buffer, 0, read)
        }
        return output.toString(Charsets.UTF_8.name())
    }

    companion object {
        private const val API_VERSION = "2026-03-10"
        private const val USER_AGENT = "AmongUsModManager-Android"
        private const val ACCEPT_JSON = "application/vnd.github+json"
        private const val ACCEPT_BINARY = "application/octet-stream"
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 45_000
        private const val MAX_JSON_BYTES = 5 * 1024 * 1024
        private const val MAX_ASSET_BYTES = 1024L * 1024L * 1024L
        private const val MAX_REDIRECTS = 3
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    }
}
