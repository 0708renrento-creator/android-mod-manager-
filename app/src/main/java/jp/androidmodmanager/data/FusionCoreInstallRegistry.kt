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
    val files: List<FusionCoreManagedFile>,
    val modSnapshot: FusionCoreModSnapshot? = null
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
    private const val FORMAT_VERSION = 2
    private val SUPPORTED_FORMAT_VERSIONS = setOf(1, 2)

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
        installedAt: Long,
        modSnapshot: FusionCoreModSnapshot? = null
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

        modSnapshot?.let(::validateSnapshot)
        val updated = FusionCoreManagedInstall(
            rootPath = rootPath,
            displayName = displayName,
            installedAt = current?.installedAt ?: installedAt,
            files = mergedFiles.values.toList(),
            modSnapshot = modSnapshot ?: current?.modSnapshot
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
            val record = JSONObject()
                .put("rootPath", install.rootPath)
                .put("displayName", install.displayName)
                .put("installedAt", install.installedAt)
                .put("files", files)
            install.modSnapshot?.let { record.put("mod", snapshotToJson(it)) }
            records.put(record)
        }
        return JSONObject()
            .put("version", FORMAT_VERSION)
            .put("installs", records)
            .toString()
    }

    fun decode(raw: String?): List<FusionCoreManagedInstall> =
        decodeOrNull(raw) ?: emptyList()

    /**
     * Version 1 ownership records are accepted and preserved. Their MOD metadata is unknown,
     * but their recorded paths and hashes remain available for safe uninstall.
     */
    fun decodeOrNull(raw: String?): List<FusionCoreManagedInstall>? {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val root = JSONObject(raw)
            val versionValue = root.opt("version")
            require(
                versionValue is Number &&
                    versionValue.toDouble().isFinite() &&
                    versionValue.toDouble() == versionValue.toInt().toDouble()
            )
            val version = (versionValue as Number).toInt()
            require(version in SUPPORTED_FORMAT_VERSIONS)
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
                val modSnapshot = if (version >= 2 && record.has("mod") && !record.isNull("mod")) {
                    snapshotFromJson(record.getJSONObject("mod"))
                } else {
                    null
                }
                decoded += FusionCoreManagedInstall(
                    rootPath = rootPath,
                    displayName = displayName,
                    installedAt = record.optLong("installedAt", 0L).coerceAtLeast(0L),
                    files = files,
                    modSnapshot = modSnapshot
                )
            }
            decoded
        }.getOrNull()
    }

    private fun snapshotToJson(snapshot: FusionCoreModSnapshot): JSONObject {
        validateSnapshot(snapshot)
        val conflicts = JSONArray()
        snapshot.conflicts.forEach(conflicts::put)
        val dllNames = JSONArray()
        snapshot.dllNames.forEach(dllNames::put)
        return JSONObject()
            .put("modId", snapshot.modId ?: JSONObject.NULL)
            .put("modName", snapshot.modName ?: JSONObject.NULL)
            .put("version", snapshot.version ?: JSONObject.NULL)
            .put("gameVersion", snapshot.gameVersion ?: JSONObject.NULL)
            .put("loader", snapshot.loader ?: JSONObject.NULL)
            .put("dependenciesJson", snapshot.dependenciesJson)
            .put("conflicts", conflicts)
            .put("dllNames", dllNames)
    }

    private fun snapshotFromJson(json: JSONObject): FusionCoreModSnapshot {
        fun optionalText(key: String): String? {
            if (!json.has(key) || json.isNull(key)) return null
            val value = json.opt(key)
            require(value is String && value.length <= 300 && value.none { it.isISOControl() })
            return value.takeIf(String::isNotBlank)
        }
        fun optionalArray(key: String): JSONArray {
            if (!json.has(key) || json.isNull(key)) return JSONArray()
            return json.optJSONArray(key)
                ?: throw IllegalArgumentException("管理記録の" + key + "配列形式が正しくありません")
        }
        val dependencies = if (json.isNull("dependenciesJson")) "[]" else json.getString("dependenciesJson")
        val conflictsJson = optionalArray("conflicts")
        val dllNamesJson = optionalArray("dllNames")
        require(conflictsJson.length() <= 200 && dllNamesJson.length() <= 100)
        val snapshot = FusionCoreModSnapshot(
            modId = optionalText("modId"),
            modName = optionalText("modName"),
            version = optionalText("version"),
            gameVersion = optionalText("gameVersion"),
            loader = optionalText("loader"),
            dependenciesJson = dependencies,
            conflicts = buildList {
                for (index in 0 until conflictsJson.length()) add(conflictsJson.getString(index))
            },
            dllNames = buildList {
                for (index in 0 until dllNamesJson.length()) add(dllNamesJson.getString(index))
            }
        )
        validateSnapshot(snapshot)
        return snapshot
    }

    private fun validateSnapshot(snapshot: FusionCoreModSnapshot) {
        listOf(snapshot.modId, snapshot.modName, snapshot.version, snapshot.gameVersion, snapshot.loader)
            .filterNotNull()
            .forEach { value ->
                require(value.length <= 300 && value.none { it.isISOControl() })
            }
        require(snapshot.dependenciesJson.length <= 64 * 1024)
        require(snapshot.conflicts.size <= 200)
        snapshot.conflicts.forEach { require(it.isNotBlank() && it.length <= 150 && it.none { ch -> ch.isISOControl() }) }
        require(snapshot.dllNames.size <= 100)
        snapshot.dllNames.forEach {
            require(it.isNotBlank() && it.length <= 255 && '/' !in it && '\\' !in it && it.none { ch -> ch.isISOControl() })
        }
    }
}