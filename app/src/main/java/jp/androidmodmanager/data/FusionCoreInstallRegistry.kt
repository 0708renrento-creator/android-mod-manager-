package jp.androidmodmanager.data

import org.json.JSONArray
import org.json.JSONObject

internal data class FusionCoreManagedFile(
    val relativePath: String,
    val sha256: String,
    val sizeBytes: Long
)

internal data class FusionCoreManagedInstall(
    val rootPath: String,
    val displayName: String,
    val installedAt: Long,
    val files: List<FusionCoreManagedFile>
)

data class FusionCoreInstalledPlugin(
    val id: String,
    val displayName: String,
    val relativePath: String,
    val isManagedByApp: Boolean,
    val canUninstall: Boolean,
    val fileCount: Int,
    val sizeBytes: Long,
    val status: String
)

/**
 * Versioned, app-private ownership index. Only paths recorded here can be removed by the manager.
 * The index never treats a discovered DLL or directory as owned merely because it exists.
 */
internal object FusionCoreInstallRegistry {
    private const val FORMAT_VERSION = 1

    fun isSafeRelativePath(value: String): Boolean {
        if (value.isBlank() || value.length > 512 || value.startsWith('/') || '\\' in value) return false
        val segments = value.split('/')
        return segments.all { segment ->
            segment.isNotBlank() &&
                segment != "." &&
                segment != ".." &&
                segment.length <= 255 &&
                ':' !in segment &&
                segment.none { it.isISOControl() }
        }
    }

    fun isSafeRootPath(value: String): Boolean =
        isSafeRelativePath(value) && '/' !in value

    fun merge(
        existing: List<FusionCoreManagedInstall>,
        rootPath: String,
        displayName: String,
        newFiles: List<FusionCoreManagedFile>,
        installedAt: Long
    ): List<FusionCoreManagedInstall> {
        require(isSafeRootPath(rootPath)) { "管理対象の保存先パスが不正です" }
        require(displayName.isNotBlank() && displayName.length <= 240) { "MOD名が不正です" }
        require(newFiles.isNotEmpty()) { "管理対象ファイルがありません" }

        val current = existing.firstOrNull { it.rootPath == rootPath }
        val mergedFiles = linkedMapOf<String, FusionCoreManagedFile>()
        current?.files?.forEach { file -> mergedFiles[file.relativePath] = file }

        newFiles.forEach { file ->
            require(isSafeRelativePath(file.relativePath)) { "管理対象ファイルのパスが不正です" }
            require(file.relativePath == rootPath || file.relativePath.startsWith("$rootPath/")) {
                "管理対象ファイルが導入フォルダーの外を指しています"
            }
            require(file.sha256.matches(Regex("[a-fA-F0-9]{64}"))) { "管理対象ファイルのハッシュが不正です" }
            require(file.sizeBytes >= 0L) { "管理対象ファイルのサイズが不正です" }
            val old = mergedFiles[file.relativePath]
            require(old == null || (old.sha256.equals(file.sha256, true) && old.sizeBytes == file.sizeBytes)) {
                "同じパスに異なる内容の管理記録があります：${file.relativePath}"
            }
            mergedFiles[file.relativePath] = file.copy(sha256 = file.sha256.lowercase())
        }

        val updated = FusionCoreManagedInstall(
            rootPath = rootPath,
            displayName = displayName,
            installedAt = current?.installedAt ?: installedAt,
            files = mergedFiles.values.toList()
        )
        return existing.filterNot { it.rootPath == rootPath } + updated
    }

    fun encode(installs: List<FusionCoreManagedInstall>): String {
        val records = JSONArray()
        installs.forEach { install ->
            require(isSafeRootPath(install.rootPath))
            require(install.files.isNotEmpty())
            val files = JSONArray()
            install.files.forEach { file ->
                require(isSafeRelativePath(file.relativePath))
                require(file.relativePath == install.rootPath || file.relativePath.startsWith("${install.rootPath}/"))
                require(file.sha256.matches(Regex("[a-fA-F0-9]{64}")))
                require(file.sizeBytes >= 0L)
                files.put(
                    JSONObject()
                        .put("path", file.relativePath)
                        .put("sha256", file.sha256.lowercase())
                        .put("sizeBytes", file.sizeBytes)
                )
            }
            records.put(
                JSONObject()
                    .put("rootPath", install.rootPath)
                    .put("displayName", install.displayName)
                    .put("installedAt", install.installedAt)
                    .put("files", files)
            )
        }
        return JSONObject()
            .put("version", FORMAT_VERSION)
            .put("installs", records)
            .toString()
    }

    /**
     * Invalid or obsolete data fails closed: callers see no removable items rather than trusting
     * malformed ownership information.
     */
    fun decode(raw: String?): List<FusionCoreManagedInstall> =
        decodeOrNull(raw) ?: emptyList()

    /**
     * Returns null for corrupt or unsupported data, but an empty list for a valid empty index.
     * Callers that are about to update the registry must distinguish these cases.
     */
    fun decodeOrNull(raw: String?): List<FusionCoreManagedInstall>? {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val root = JSONObject(raw)
            require(root.optInt("version", -1) == FORMAT_VERSION)
            val records = root.getJSONArray("installs")
            val decoded = mutableListOf<FusionCoreManagedInstall>()
            val seenRoots = mutableSetOf<String>()
            for (recordIndex in 0 until records.length()) {
                val record = records.getJSONObject(recordIndex)
                val rootPath = record.getString("rootPath")
                require(isSafeRootPath(rootPath) && seenRoots.add(rootPath))
                val displayName = record.getString("displayName")
                require(displayName.isNotBlank() && displayName.length <= 240)
                val filesJson = record.getJSONArray("files")
                require(filesJson.length() in 1..2_000)
                val seenPaths = mutableSetOf<String>()
                val files = buildList {
                    for (fileIndex in 0 until filesJson.length()) {
                        val item = filesJson.getJSONObject(fileIndex)
                        val path = item.getString("path")
                        val hash = item.getString("sha256").lowercase()
                        val size = item.getLong("sizeBytes")
                        require(isSafeRelativePath(path))
                        require(path == rootPath || path.startsWith("$rootPath/"))
                        require(seenPaths.add(path))
                        require(hash.matches(Regex("[a-f0-9]{64}")) && size >= 0L)
                        add(FusionCoreManagedFile(path, hash, size))
                    }
                }
                decoded += FusionCoreManagedInstall(
                    rootPath = rootPath,
                    displayName = displayName,
                    installedAt = record.optLong("installedAt", 0L).coerceAtLeast(0L),
                    files = files
                )
            }
            decoded
        }.getOrNull()
    }
}
