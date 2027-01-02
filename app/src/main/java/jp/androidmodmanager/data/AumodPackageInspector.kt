package jp.androidmodmanager.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream
import java.util.zip.ZipFile

data class AumodDependency(
    val id: String,
    val versionRange: String,
    val optional: Boolean
)

data class AumodFileDeclaration(
    val path: String,
    val sha256: String,
    val role: String
)

data class AumodPackageManifest(
    val modId: String,
    val name: String,
    val version: String,
    val author: String,
    val gameVersion: String,
    val runtime: String,
    val runtimeApi: String,
    val abis: List<String>,
    val entryAssembly: String,
    val dependencies: List<AumodDependency>,
    val conflicts: List<String>,
    val files: List<AumodFileDeclaration>
)

data class AumodPackageInspection(
    val manifest: AumodPackageManifest,
    val verifiedFileCount: Int,
    val totalExpandedBytes: Long,
    val entryAssemblySize: Long,
    val archiveSha256: String
)

/**
 * Read-only validator for the first Android MOD Manager package format.
 *
 * AUMOD is a ZIP container with a root aumod.json manifest. This class validates
 * paths, target declarations, payload hashes and managed-assembly headers. It
 * never extracts files, loads assemblies, executes code or changes the game.
 */
object AumodPackageInspector {
    const val MANIFEST_NAME = "aumod.json"
    const val FORMAT_VERSION = 1
    const val RUNTIME_ID = "android-mod-manager"
    const val RUNTIME_API = "1.0"
    const val GAME_PACKAGE = "com.innersloth.spacemafia"
    const val SUPPORTED_ABI = "arm64-v8a"

    private const val MAX_ARCHIVE_BYTES = 512L * 1024L * 1024L
    private const val MAX_TOTAL_EXPANDED_BYTES = 256L * 1024L * 1024L
    private const val MAX_SINGLE_FILE_BYTES = 128L * 1024L * 1024L
    private const val MAX_ENTRIES = 256
    private const val MAX_FILES = 128
    private const val MAX_MANIFEST_BYTES = 256 * 1024
    private const val MAX_PE_HEADER_BYTES = 2 * 1024 * 1024
    private const val MAX_JSON_NESTING = 64
    private const val MAX_CONTENT_SIGNATURE_BYTES = 8
    private const val MAX_MANAGED_ASSEMBLIES = 16
    private const val MAX_DEPENDENCIES = 64
    private const val MAX_CONFLICTS = 64
    private const val MAX_PATH_LENGTH = 240

    private val idPattern = Regex("^[a-z0-9](?:[a-z0-9._-]{1,78}[a-z0-9])?$")
    private val versionPattern = Regex("^[0-9]+\\.[0-9]+\\.[0-9]+(?:[-+][0-9A-Za-z.-]+)?$")
    private val GAME_VERSION_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._+-]{0,63}$")
    private val rangePattern = Regex("^[0-9A-Za-z*<>=.^~|+ -]{1,64}$")
    private val hashPattern = Regex("^[a-fA-F0-9]{64}$")
    private val allowedRoles = setOf("entrypoint", "managed-library", "asset", "config")
    private val blockedExtensions = setOf(
        "so", "exe", "com", "bat", "cmd", "ps1", "psm1", "sh", "apk", "dex", "jar",
        "msi", "dylib", "lua", "js", "mjs", "cjs", "py", "pyc", "pyo", "class", "wasm"
    )

    private data class ActualFile(
        val path: String,
        val sizeBytes: Long,
        val sha256: String,
        val peHeader: ByteArray?,
        val hasExecutableSignature: Boolean
    )

    fun inspect(file: File): AumodPackageInspection {
        require(file.isFile) { "AUMODファイルが見つかりません" }
        val initialArchiveSize = file.length()
        require(initialArchiveSize in 1L..MAX_ARCHIVE_BYTES) {
            "AUMODファイルのサイズが上限（512MB）を超えています"
        }

        val archiveDigest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) archiveDigest.update(buffer, 0, read)
            }
        }
        val archiveHash = archiveDigest.digest().toHexString()
        val centralDirectoryPaths = readCentralDirectoryPaths(file)

        val actualFiles = linkedMapOf<String, ActualFile>()
        val seenPaths = mutableSetOf<String>()
        var manifestBytes: ByteArray? = null
        var totalExpandedBytes = 0L
        var entryCount = 0
        var managedAssemblyCount = 0

        try {
            ZipInputStream(BufferedInputStream(FileInputStream(file))).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    entryCount++
                    require(entryCount <= MAX_ENTRIES) {
                        "AUMOD内の項目数が上限（256件）を超えています"
                    }

                    val rawName = entry.name ?: error("AUMOD内にファイル名のない項目があります")
                    val path = normalizePath(rawName, entry.isDirectory)
                    val key = path.lowercase(Locale.ROOT)
                    require(seenPaths.add(key)) {
                        "AUMOD内に同じパス、または大文字・小文字だけが異なる重複パスがあります：" + path
                    }

                    if (entry.isDirectory) {
                        require(zip.read() == -1) {
                            "AUMOD内のフォルダー項目にファイルデータが含まれています：" + path
                        }
                        zip.closeEntry()
                        continue
                    }

                    require(actualFiles.size < MAX_FILES + 1) {
                        "AUMOD内のファイル数が上限（128件）を超えています"
                    }

                    val isManifest = path == MANIFEST_NAME
                    if (isManifest) {
                        require(manifestBytes == null) { "AUMODマニフェストが重複しています" }
                    }

                    val extension = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    require(extension !in blockedExtensions) {
                        "現在のAUMOD仕様で未対応の実行形式またはネイティブライブラリがあります：" + path
                    }

                    val isManagedAssembly = extension == "dll"
                    if (isManagedAssembly) {
                        managedAssemblyCount++
                        require(managedAssemblyCount <= MAX_MANAGED_ASSEMBLIES) {
                            "AUMOD内の管理対象DLL数が上限（16件）を超えています"
                        }
                    }

                    val digest = MessageDigest.getInstance("SHA-256")
                    val manifestOutput = if (isManifest) ByteArrayOutputStream() else null
                    val peOutput = if (isManagedAssembly) ByteArrayOutputStream() else null
                    val signatureOutput = if (!isManifest && !isManagedAssembly) ByteArrayOutputStream() else null
                    var entryBytes = 0L
                    val buffer = ByteArray(32 * 1024)

                    while (true) {
                        val read = zip.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue

                        entryBytes = Math.addExact(entryBytes, read.toLong())
                        totalExpandedBytes = Math.addExact(totalExpandedBytes, read.toLong())
                        require(entryBytes <= MAX_SINGLE_FILE_BYTES) {
                            "AUMOD内の単一ファイルが上限（128MB）を超えています：" + path
                        }
                        require(totalExpandedBytes <= MAX_TOTAL_EXPANDED_BYTES) {
                            "AUMODの展開後合計サイズが上限（256MB）を超えています"
                        }
                        digest.update(buffer, 0, read)

                        if (manifestOutput != null) {
                            require(manifestOutput.size() + read <= MAX_MANIFEST_BYTES) {
                                "aumod.jsonが上限（256KB）を超えています"
                            }
                            manifestOutput.write(buffer, 0, read)
                        }
                        if (peOutput != null && peOutput.size() < MAX_PE_HEADER_BYTES) {
                            val amount = minOf(read, MAX_PE_HEADER_BYTES - peOutput.size())
                            peOutput.write(buffer, 0, amount)
                        }
                        if (signatureOutput != null && signatureOutput.size() < MAX_CONTENT_SIGNATURE_BYTES) {
                            val amount = minOf(read, MAX_CONTENT_SIGNATURE_BYTES - signatureOutput.size())
                            signatureOutput.write(buffer, 0, amount)
                        }
                    }

                    val contentHash = digest.digest().toHexString()
                    if (isManifest) manifestBytes = manifestOutput?.toByteArray()
                    val contentSignature = signatureOutput?.toByteArray() ?: ByteArray(0)
                    actualFiles[key] = ActualFile(
                        path = path,
                        sizeBytes = entryBytes,
                        sha256 = contentHash,
                        peHeader = peOutput?.toByteArray(),
                        hasExecutableSignature = !isManifest && (
                            isManagedAssembly || looksLikeExecutableSignature(contentSignature)
                        )
                    )
                    zip.closeEntry()
                }
            }
        } catch (error: ArithmeticException) {
            throw IllegalArgumentException("AUMODのサイズ計算で上限を超えました", error)
        } catch (error: java.util.zip.ZipException) {
            throw IllegalArgumentException("AUMOD ZIPが破損しているか、正しいZIP形式ではありません", error)
        }

        require(seenPaths == centralDirectoryPaths) {
            "ZIP中央ディレクトリとローカルファイル項目が一致しません。AUMODが不完全な可能性があります"
        }

        require(file.length() == initialArchiveSize && sha256File(file) == archiveHash) {
            "検証中にAUMODファイルが変更されました。もう一度取り込んでください"
        }

        val parsedManifest = manifestBytes
            ?: throw IllegalArgumentException("ルート直下にaumod.jsonがありません")
        val actualFileKeys = actualFiles.keys
        actualFileKeys.forEach { filePath ->
            val segments = filePath.split('/')
            for (index in 1 until segments.size) {
                val parentPath = segments.take(index).joinToString("/").lowercase(Locale.ROOT)
                require(parentPath !in actualFileKeys) {
                    "AUMOD内でファイルとフォルダーのパスが衝突しています：" + filePath
                }
            }
        }
        val manifest = parseManifest(parsedManifest)

        val declaredByKey = manifest.files.associateBy {
            it.path.lowercase(Locale.ROOT)
        }
        require(declaredByKey.size == manifest.files.size) {
            "aumod.json内に重複したファイルパスがあります"
        }

        val actualPayload = actualFiles.filterKeys { it != MANIFEST_NAME }
        require(actualPayload.size == manifest.files.size) {
            "AUMOD内のファイル数とaumod.jsonのfiles一覧が一致しません"
        }

        manifest.files.forEach { declared ->
            val key = declared.path.lowercase(Locale.ROOT)
            val actual = actualPayload[key]
                ?: throw IllegalArgumentException("宣言されたファイルがAUMOD内にありません：" + declared.path)
            require(actual.path == declared.path) {
                "ファイルパスの大文字・小文字がaumod.jsonと一致しません：" + declared.path
            }
            require(actual.sha256.equals(declared.sha256, ignoreCase = true)) {
                "SHA-256が一致しません。破損または改変の可能性があります：" + declared.path
            }
        }

        val entry = manifest.files.single { it.role == "entrypoint" }
        require(entry.path == manifest.entryAssembly) {
            "entryAssemblyとentrypointファイルの宣言が一致しません"
        }
        val entryActual = actualPayload[entry.path.lowercase(Locale.ROOT)]
            ?: error("エントリアセンブリがありません")
        require(entryActual.path.endsWith(".dll", ignoreCase = true)) {
            "entryAssemblyはDLLファイルを指定してください"
        }

        manifest.files.forEach { declaration ->
            val actual = actualPayload.getValue(declaration.path.lowercase(Locale.ROOT))
            val extension = declaration.path.substringAfterLast('.', "").lowercase(Locale.ROOT)
            when (declaration.role) {
                "entrypoint", "managed-library" -> {
                    require(extension == "dll") {
                        "managed-assemblyロールにはDLLを指定してください：" + declaration.path
                    }
                    val pe = ManagedAssemblyInspector.inspect(actual.peHeader ?: ByteArray(0))
                    require(pe.isPe && pe.managed == true && pe.validClrHeader) {
                        "DLLのPE/CLRヘッダーまたはCLRメタデータ位置を検証できません：" + declaration.path
                    }
                }
                "asset", "config" -> {
                    require(extension != "dll") {
                        "DLLをasset/configとして登録できません：" + declaration.path
                    }
                    require(!actual.hasExecutableSignature) {
                        "asset/config内に実行可能形式またはネストされた実行コンテナが含まれています：" + declaration.path
                    }
                }
            }
        }

        return AumodPackageInspection(
            manifest = manifest,
            verifiedFileCount = manifest.files.size,
            totalExpandedBytes = totalExpandedBytes,
            entryAssemblySize = entryActual.sizeBytes,
            archiveSha256 = archiveHash
        )
    }

    private fun readCentralDirectoryPaths(file: File): Set<String> = try {
        ZipFile(file).use { archive ->
            val paths = linkedSetOf<String>()
            val entries = archive.entries()
            var count = 0
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                count++
                require(count <= MAX_ENTRIES) { "AUMOD内の項目数が上限（256件）を超えています" }
                val path = normalizePath(entry.name, entry.isDirectory)
                require(paths.add(path.lowercase(Locale.ROOT))) {
                    "ZIP中央ディレクトリに重複したパスがあります：" + path
                }
            }
            paths
        }
    } catch (error: java.util.zip.ZipException) {
        throw IllegalArgumentException("AUMOD ZIP中央ディレクトリが存在しないか、破損しています", error)
    }

    private fun parseManifest(bytes: ByteArray): AumodPackageManifest {
        validateJsonNesting(bytes)
        val root = try {
            JSONObject(bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF"))
        } catch (error: Exception) {
            throw IllegalArgumentException("aumod.jsonをJSONとして読み取れません", error)
        }

        require(stringValue(root, "format") == "AUMOD") {
            "aumod.jsonのformatはAUMODである必要があります"
        }
        val versionValue = root.opt("formatVersion")
        require(
            versionValue is Number &&
                versionValue.toDouble().isFinite() &&
                versionValue.toDouble() == FORMAT_VERSION.toDouble()
        ) {
            "未対応のAUMODフォーマットバージョンです"
        }

        val mod = root.optJSONObject("mod") ?: error("aumod.jsonにmodオブジェクトがありません")
        val target = root.optJSONObject("target") ?: error("aumod.jsonにtargetオブジェクトがありません")
        val modId = stringValue(mod, "id")
        require(idPattern.matches(modId)) { "MOD IDの形式が正しくありません" }

        val name = stringValue(mod, "name")
        require(name.length in 1..80) { "MOD名は1〜80文字で指定してください" }
        val version = stringValue(mod, "version")
        require(versionPattern.matches(version)) { "MODバージョンはx.y.z形式で指定してください" }
        val author = stringValue(mod, "author")
        require(author.length in 1..80) { "作者名は1〜80文字で指定してください" }

        val platform = stringValue(target, "platform")
        require(platform == "android") { "このAUMODはAndroid専用ではありません" }
        val gamePackage = stringValue(target, "gamePackage")
        require(gamePackage == GAME_PACKAGE) { "対象ゲームがAmong Us Androidではありません" }
        val runtime = stringValue(target, "runtime")
        require(runtime == RUNTIME_ID) { "このAUMODはAndroid MOD Manager Runtime向けではありません" }
        val runtimeApi = stringValue(target, "runtimeApi")
        require(runtimeApi == RUNTIME_API) { "未対応のAndroid MOD Manager Runtime APIです" }
        val gameVersion = stringValue(target, "gameVersion")
        require(gameVersion.matches(GAME_VERSION_PATTERN) && gameVersion != "*") {
            "対象Among Usバージョンを明示してください"
        }

        val abiArray = rootArray(target, "abi")
        require(abiArray.length() in 1..4) { "target.abiは1〜4件で指定してください" }
        val abis = stringArray(abiArray, "target.abi")
        require(abis.distinct().size == abis.size) { "target.abiに重複があります" }
        require(abis.all { it == SUPPORTED_ABI } && SUPPORTED_ABI in abis) {
            "現在のAUMOD仕様が対応するABIはarm64-v8aのみです"
        }

        val entryAssembly = normalizePath(stringValue(root, "entryAssembly"), false)
        require(entryAssembly.endsWith(".dll", ignoreCase = true)) {
            "entryAssemblyはDLLパスを指定してください"
        }

        val fileArray = rootArray(root, "files")
        require(fileArray.length() in 1..MAX_FILES) {
            "filesは1〜128件で指定してください"
        }
        val files = (0 until fileArray.length()).map { index ->
            val item = fileArray.optJSONObject(index) ?: error("files[" + index + "]がオブジェクトではありません")
            val path = normalizePath(stringValue(item, "path"), false)
            val hash = stringValue(item, "sha256")
            require(hashPattern.matches(hash)) { "SHA-256の形式が正しくありません：" + path }
            val role = stringValue(item, "role")
            require(role in allowedRoles) { "未対応のファイルroleです：" + role }
            AumodFileDeclaration(path, hash.lowercase(Locale.ROOT), role)
        }
        require(files.count { it.role == "entrypoint" } == 1) {
            "entrypointロールは必ず1件だけ指定してください"
        }
        require(files.count { it.role == "managed-library" } <= MAX_MANAGED_ASSEMBLIES - 1) {
            "managed-libraryが上限を超えています"
        }

        val dependencies = parseDependencies(optionalArray(root, "dependencies"))
        val conflicts = parseConflicts(optionalArray(root, "conflicts"))

        return AumodPackageManifest(
            modId = modId,
            name = name,
            version = version,
            author = author,
            gameVersion = gameVersion,
            runtime = runtime,
            runtimeApi = runtimeApi,
            abis = abis,
            entryAssembly = entryAssembly,
            dependencies = dependencies,
            conflicts = conflicts,
            files = files
        )
    }

    private fun optionalArray(root: JSONObject, key: String): JSONArray? {
        if (!root.has(key)) return null
        return root.optJSONArray(key)
            ?: throw IllegalArgumentException(key + "は配列で指定してください")
    }

    private fun parseDependencies(array: JSONArray?): List<AumodDependency> {
        if (array == null) return emptyList()
        require(array.length() <= MAX_DEPENDENCIES) { "dependenciesが上限（64件）を超えています" }
        val values = (0 until array.length()).map { index ->
            val item = array.optJSONObject(index) ?: error("dependencies[" + index + "]がオブジェクトではありません")
            val id = stringValue(item, "id")
            require(idPattern.matches(id)) { "依存MOD IDの形式が正しくありません：" + id }
            val versionRange = stringValue(item, "versionRange")
            require(rangePattern.matches(versionRange)) { "依存MODのversionRangeが正しくありません：" + id }
            val optionalValue = if (item.has("optional")) item.opt("optional") else false
            require(optionalValue is Boolean) { "dependencies.optionalはbooleanで指定してください" }
            AumodDependency(id, versionRange, optionalValue)
        }
        require(values.map { it.id }.distinct().size == values.size) {
            "dependenciesに同じMOD IDが重複しています"
        }
        return values
    }

    private fun parseConflicts(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        require(array.length() <= MAX_CONFLICTS) { "conflictsが上限（64件）を超えています" }
        val values = stringArray(array, "conflicts")
        values.forEach { id -> require(idPattern.matches(id)) { "conflicts内のMOD IDが正しくありません：" + id } }
        require(values.distinct().size == values.size) { "conflictsに同じMOD IDが重複しています" }
        return values
    }

    private fun stringArray(array: JSONArray, label: String): List<String> =
        (0 until array.length()).map { index ->
            val value = array.opt(index)
            require(value is String && value.isNotBlank() && value.length <= 80) {
                label + "[" + index + "]は1〜80文字の文字列で指定してください"
            }
            value.trim()
        }

    private fun rootArray(root: JSONObject, key: String): JSONArray =
        root.optJSONArray(key) ?: throw IllegalArgumentException(key + "配列がありません")

    private fun stringValue(root: JSONObject, key: String): String {
        val value = root.opt(key)
        require(value is String) { key + "は文字列で指定してください" }
        val trimmed = value.trim()
        require(trimmed.isNotEmpty()) { key + "を空にできません" }
        return trimmed
    }

    internal fun normalizePath(raw: String, directory: Boolean): String {
        require(raw.isNotBlank() && raw.length <= MAX_PATH_LENGTH) { "AUMOD内に空または長すぎるパスがあります" }
        require('\\' !in raw && '\u0000' !in raw) { "AUMODのパスには/区切りを使用してください" }
        require(!raw.startsWith("/") && !Regex("^[A-Za-z]:").containsMatchIn(raw)) {
            "AUMOD内に絶対パスがあります"
        }
        val value = if (directory) raw.trimEnd('/') else raw
        val segments = value.split('/')
        require(value.isNotBlank() && segments.size <= 16 && segments.all { segment ->
            segment.isNotBlank() && segment != "." && segment != ".." &&
                segment.length <= 80 && segment.none { it.isISOControl() } && ':' !in segment
        }) {
            "AUMOD内に危険または不正な相対パスがあります：" + raw.take(100)
        }
        return segments.joinToString("/")
    }

    private fun validateJsonNesting(bytes: ByteArray) {
        val text = bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
        val stack = CharArray(MAX_JSON_NESTING)
        var depth = 0
        var inString = false
        var escaped = false

        text.forEach { character ->
            if (inString) {
                when {
                    escaped -> escaped = false
                    character == '\\' -> escaped = true
                    character == '"' -> inString = false
                }
            } else {
                when (character) {
                    '"' -> inString = true
                    '{', '[' -> {
                        require(depth < MAX_JSON_NESTING) {
                            "aumod.jsonの入れ子が上限（" + MAX_JSON_NESTING + "階層）を超えています"
                        }
                        stack[depth++] = character
                    }
                    '}', ']' -> {
                        require(depth > 0) { "aumod.jsonの括弧構造が正しくありません" }
                        val opening = stack[--depth]
                        require(
                            (opening == '{' && character == '}') ||
                                (opening == '[' && character == ']')
                        ) { "aumod.jsonの括弧構造が正しくありません" }
                    }
                }
            }
        }
        require(!inString && depth == 0) { "aumod.jsonの文字列または括弧構造が閉じていません" }
    }

    private fun looksLikeExecutableSignature(bytes: ByteArray): Boolean {
        fun startsWith(vararg signature: Int): Boolean =
            bytes.size >= signature.size && signature.indices.all {
                (bytes[it].toInt() and 0xff) == signature[it]
            }

        return startsWith(0x4d, 0x5a) ||
            startsWith(0x7f, 0x45, 0x4c, 0x46) ||
            startsWith(0x64, 0x65, 0x78, 0x0a) ||
            startsWith(0xfe, 0xed, 0xfa, 0xce) ||
            startsWith(0xce, 0xfa, 0xed, 0xfe) ||
            startsWith(0xfe, 0xed, 0xfa, 0xcf) ||
            startsWith(0xcf, 0xfa, 0xed, 0xfe) ||
            startsWith(0xca, 0xfe, 0xba, 0xbe) ||
            startsWith(0x00, 0x61, 0x73, 0x6d) ||
            startsWith(0x50, 0x4b, 0x03, 0x04) ||
            startsWith(0x52, 0x61, 0x72, 0x21) ||
            startsWith(0x37, 0x7a, 0xbc, 0xaf) ||
            startsWith(0x1f, 0x8b) ||
            startsWith(0x23, 0x21)
    }

    private fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        return digest.digest().toHexString()
    }

    private fun ByteArray.toHexString(): String =
        joinToString("") { "%02x".format(it) }
}
