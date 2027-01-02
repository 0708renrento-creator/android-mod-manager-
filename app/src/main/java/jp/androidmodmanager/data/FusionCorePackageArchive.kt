package jp.androidmodmanager.data

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream
import java.util.zip.ZipFile
import java.util.zip.ZipException

data class PreparedFusionPluginFile(
    val relativePath: String,
    val localFile: File,
    val sizeBytes: Long,
    val sha256: String,
    val isManagedAssembly: Boolean,
    val architecture: String?
)

data class PreparedFusionPluginPackage(
    val workspace: File,
    val files: List<PreparedFusionPluginFile>,
    val managedDllCount: Int,
    val totalExpandedBytes: Long
)

/**
 * Validates and stages a BepInEx plugin ZIP without executing its contents.
 *
 * All safe package files are kept in their relative layout so plugin resources remain beside
 * their assemblies. Every DLL must be a managed PE assembly. Native libraries and PC launchers
 * are rejected because this installer currently deploys managed plugins only.
 */
object FusionCorePackageArchive {
    private const val MAX_ARCHIVE_BYTES = 512L * 1024L * 1024L
    private const val MAX_ENTRIES = 2_000
    private const val MAX_TOTAL_EXPANDED_BYTES = 512L * 1024L * 1024L
    private const val MAX_DLL_COUNT = 32
    private const val MAX_SINGLE_DLL_BYTES = 128L * 1024L * 1024L
    private const val MAX_TOTAL_DLL_BYTES = 256L * 1024L * 1024L
    private const val MAX_PE_HEADER_BYTES = 2 * 1024 * 1024
    private const val BUFFER_SIZE = 32 * 1024

    private val BLOCKED_EXTENSIONS = setOf(
        "so", "exe", "com", "bat", "cmd", "ps1", "sh", "apk", "dex", "jar", "msi", "dylib"
    )
    private val PC_BOOTSTRAP_FILES = setOf(
        "winhttp.dll", "doorstop_config.ini", "among us.exe", "unityplayer.dll"
    )

    fun prepare(zipFile: File, workspace: File): PreparedFusionPluginPackage {
        require(zipFile.isFile) { "MOD ZIPが見つかりません" }
        require(zipFile.length() in 1L..MAX_ARCHIVE_BYTES) {
            "MOD ZIPのサイズが上限（512MB）を超えています"
        }
        val centralDirectoryPaths = readCentralDirectoryPaths(zipFile)
        require(!workspace.exists() || workspace.deleteRecursively()) {
            "一時保存フォルダーを初期化できません"
        }
        check(workspace.mkdirs() || workspace.isDirectory) { "一時保存フォルダーを作成できません" }

        val preparedFiles = mutableListOf<PreparedFusionPluginFile>()
        val seenPaths = mutableSetOf<String>()
        var entryCount = 0
        var totalExpandedBytes = 0L
        var totalDllBytes = 0L
        var dllCount = 0

        try {
            ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    entryCount++
                    require(entryCount <= MAX_ENTRIES) { "ZIP内の項目数が上限（2,000件）を超えています" }

                    val rawName = entry.name ?: error("ZIP内にファイル名のない項目があります")
                    val isDirectory = entry.isDirectory || rawName.endsWith("/") || rawName.endsWith("\\")
                    val relativePath = normalizeEntryPath(rawName, isDirectory)
                    val normalizedKey = relativePath.lowercase(Locale.ROOT)
                    require(seenPaths.add(normalizedKey)) {
                        "ZIP内に同じパスまたは大文字・小文字だけが異なる重複項目があります：$relativePath"
                    }

                    val segments = relativePath.split('/')
                    val baseName = segments.last()
                    val lowerName = baseName.lowercase(Locale.ROOT)
                    val extension = lowerName.substringAfterLast('.', "")
                    require(lowerName !in PC_BOOTSTRAP_FILES) {
                        "PC版起動ファイルを含むZIPです。Android用BepInExプラグインZIPを選択してください：$baseName"
                    }
                    require(segments.none { it.equals("MelonLoader", ignoreCase = true) }) {
                        "MelonLoader用またはPC用のパッケージ構成を検出しました。FusionCore用のBepInExプラグインZIPを選択してください。"
                    }
                    require(
                        segments.zipWithNext().none { (parent, child) ->
                            parent.equals("BepInEx", true) && child.equals("core", true)
                        }
                    ) {
                        "BepInEx本体ファイルを含むZIPはプラグインとして導入できません。MOD本体のZIPを選択してください。"
                    }
                    require(extension !in BLOCKED_EXTENSIONS) {
                        "このZIPには現在の導入機能が扱えない実行ファイルまたはネイティブライブラリが含まれています：$baseName"
                    }

                    if (isDirectory) {
                        val directory = safeOutputFile(workspace, relativePath)
                        check(directory.mkdirs() || directory.isDirectory) {
                            "ZIP内フォルダーを作成できません：$relativePath"
                        }
                        require(zip.read() == -1) {
                            "ZIP内のフォルダー項目にファイルデータが含まれています：$relativePath"
                        }
                        zip.closeEntry()
                        continue
                    }

                    val isDll = extension == "dll"
                    if (isDll) {
                        dllCount++
                        require(dllCount <= MAX_DLL_COUNT) {
                            "ZIP内のDLL数が上限（32件）を超えています"
                        }
                    }

                    val target = safeOutputFile(workspace, relativePath)
                    target.parentFile?.let { parent ->
                        check(parent.mkdirs() || parent.isDirectory) {
                            "ZIP内フォルダーを作成できません：${parent.name}"
                        }
                    }

                    val digest = MessageDigest.getInstance("SHA-256")
                    val peHeader = if (isDll) ByteArrayOutputStream() else null
                    var entryBytes = 0L
                    FileOutputStream(target).use { output ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        while (true) {
                            val read = zip.read(buffer)
                            if (read < 0) break
                            if (read == 0) continue

                            entryBytes += read.toLong()
                            totalExpandedBytes += read.toLong()
                            require(totalExpandedBytes <= MAX_TOTAL_EXPANDED_BYTES) {
                                "ZIPの展開サイズが512MBの上限を超えています"
                            }
                            if (isDll) {
                                require(entryBytes <= MAX_SINGLE_DLL_BYTES) {
                                    "DLLのサイズが上限（128MB）を超えています：$baseName"
                                }
                                totalDllBytes += read.toLong()
                                require(totalDllBytes <= MAX_TOTAL_DLL_BYTES) {
                                    "DLLの合計サイズが上限（256MB）を超えています"
                                }
                                if (peHeader != null && peHeader.size() < MAX_PE_HEADER_BYTES) {
                                    val amount = minOf(read, MAX_PE_HEADER_BYTES - peHeader.size())
                                    peHeader.write(buffer, 0, amount)
                                }
                            }

                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                        }
                        output.fd.sync()
                    }

                    val hash = digest.digest().toHexString()
                    if (isDll) {
                        val inspection = ManagedAssemblyInspector.inspect(peHeader?.toByteArray() ?: ByteArray(0))
                        require(inspection.isPe && inspection.managed == true) {
                            "ZIP内のDLL「$baseName」は管理対象.NETアセンブリではありません。WindowsネイティブDLLや不明なDLLは導入できません。"
                        }
                    }

                    preparedFiles += PreparedFusionPluginFile(
                        relativePath = relativePath,
                        localFile = target,
                        sizeBytes = entryBytes,
                        sha256 = hash,
                        isManagedAssembly = isDll,
                        architecture = if (isDll) {
                            ManagedAssemblyInspector.inspect(peHeader?.toByteArray() ?: ByteArray(0)).architecture
                        } else null
                    )
                    zip.closeEntry()
                }
            }

            require(seenPaths == centralDirectoryPaths) {
                "ZIP中央ディレクトリとローカルファイル項目が一致しません。アーカイブが不完全か、破損している可能性があります"
            }
            require(dllCount > 0) {
                "ZIP内に管理対象DLLが見つかりません。Android対応のFusionCore/BepInExプラグインZIPを選択してください。"
            }
            return PreparedFusionPluginPackage(
                workspace = workspace,
                files = preparedFiles,
                managedDllCount = dllCount,
                totalExpandedBytes = totalExpandedBytes
            )
        } catch (error: Throwable) {
            workspace.deleteRecursively()
            throw error
        }
    }

    private fun readCentralDirectoryPaths(zipFile: File): Set<String> = try {
        ZipFile(zipFile).use { archive ->
            val paths = linkedSetOf<String>()
            val entries = archive.entries()
            var count = 0
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                count++
                require(count <= MAX_ENTRIES) {
                    "ZIP内の項目数が上限（2,000件）を超えています"
                }
                val relativePath = normalizeEntryPath(
                    entry.name,
                    entry.isDirectory || entry.name.endsWith("/") || entry.name.endsWith("\\")
                )
                require(paths.add(relativePath.lowercase(Locale.ROOT))) {
                    "ZIP中央ディレクトリに同じパスまたは大文字・小文字だけが異なる重複項目があります：$relativePath"
                }
            }
            paths
        }
    } catch (error: ZipException) {
        throw IllegalArgumentException(
            "ZIP中央ディレクトリが存在しないか、アーカイブが破損しています",
            error
        )
    }

    private fun normalizeEntryPath(rawName: String, isDirectory: Boolean): String {
        val unified = rawName.replace('\\', '/')
        require(unified.isNotBlank() && !unified.startsWith('/')) {
            "ZIP内に絶対パスまたは空のパスがあります"
        }
        require(!Regex("^[A-Za-z]:").containsMatchIn(unified)) {
            "ZIP内にWindows絶対パスがあります"
        }
        val withoutTrailingSlash = if (isDirectory) unified.trimEnd('/') else unified
        val segments = withoutTrailingSlash.split('/')
        require(
            withoutTrailingSlash.isNotBlank() &&
                segments.none { it.isBlank() || it == "." || it == ".." }
        ) {
            "ZIP内に不正なファイルパスがあります：$rawName"
        }
        return segments.joinToString("/")
    }

    private fun safeOutputFile(root: File, relativePath: String): File {
        val canonicalRoot = root.canonicalFile
        val output = File(canonicalRoot, relativePath).canonicalFile
        require(output.path.startsWith(canonicalRoot.path + File.separator)) {
            "ZIP内に保存先フォルダーの外を指すパスがあります：$relativePath"
        }
        return output
    }

    private fun ByteArray.toHexString(): String =
        joinToString("") { "%02x".format(it) }
}
