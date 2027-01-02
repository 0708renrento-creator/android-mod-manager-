package jp.androidmodmanager.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID

data class FusionCoreStatus(
    val installed: Boolean,
    val versionName: String? = null,
    val storageRootConfigured: Boolean = false
)

/**
 * SAF-only bridge to FusionCore's documented external data layout.
 *
 * This class copies a user-selected managed DLL or validated plugin ZIP into
 * FusionCore/<Among Us package>/BepInEx/plugins. It never loads plugin code in this app.
 * FusionCore remains responsible for loading the plugin when the user launches the game.
 */
class FusionCoreIntegration(private val context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    fun checkStatus(): FusionCoreStatus {
        val info = installedPackageInfo(FUSION_CORE_PACKAGE)
        val configured = runCatching { resolveStorageRoot() }.isSuccess
        return FusionCoreStatus(
            installed = info != null,
            versionName = info?.versionName,
            storageRootConfigured = configured
        )
    }

    fun launch(): Boolean = launchPackage(FUSION_CORE_PACKAGE)

    fun openReleasesPage(): Boolean = try {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(FUSION_CORE_RELEASES_URL))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    } catch (_: Exception) {
        false
    }

    /**
     * Stores a persistable SAF tree permission. The selected directory must be named FusionCore
     * so files cannot accidentally be copied into an unrelated folder.
     */
    fun saveStorageRoot(treeUri: Uri): String {
        val root = DocumentFile.fromTreeUri(context, treeUri)
            ?: error("選択したフォルダーを開けません")
        require(root.isDirectory) { "FusionCoreフォルダーを選択してください" }

        val documentId = runCatching {
            DocumentsContract.getTreeDocumentId(treeUri).trimEnd('/')
        }.getOrNull()

        val isPrimaryFusionCoreRoot =
            root.name.equals(FUSION_CORE_FOLDER, ignoreCase = true) &&
                documentId.equals("primary:$FUSION_CORE_FOLDER", ignoreCase = true)
        require(isPrimaryFusionCoreRoot && root.canWrite()) {
            "Android内部ストレージ直下の「FusionCore」フォルダーを選択し、書き込み権限を許可してください"
        }

        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        context.contentResolver.takePersistableUriPermission(treeUri, flags)
        val persisted = context.contentResolver.persistedUriPermissions.any {
            it.uri == treeUri && it.isReadPermission && it.isWritePermission
        }
        require(persisted) { "FusionCoreフォルダーへの継続アクセス権を保存できませんでした" }
        preferences.edit().putString(KEY_STORAGE_TREE_URI, treeUri.toString()).apply()
        return root.name ?: FUSION_CORE_FOLDER
    }

    /**
     * Copies one inspected managed .NET DLL to FusionCore's standard BepInEx plugin directory.
     * A managed PE header alone is not proof that a DLL targets FusionCore / .NET 10 / Among Us.
     */
    suspend fun installManagedPlugin(file: ImportedFile, metadata: ModMetadata): String =
        withContext(Dispatchers.IO) {
            require(file.fileType.equals("DLL", ignoreCase = true)) {
                "FusionCoreへの直接導入はDLLファイルに対応しています"
            }
            require(metadata.fileId == file.id && metadata.managedAssembly == true) {
                "先にDLLを解析し、管理対象.NETアセンブリと確認してください"
            }
            require(file.displayName.endsWith(".dll", ignoreCase = true)) {
                "ファイル名がDLL形式ではありません"
            }
            require(file.sizeBytes in 1L..MAX_PLUGIN_BYTES) {
                "DLLのサイズが導入上限（128MB）を超えています"
            }

            val source = File(file.storedPath)
            require(source.isFile && source.length() == file.sizeBytes) {
                "元のDLLが見つからないか、サイズが一致しません"
            }

            val expectedHash = file.sha256.lowercase()
            require(expectedHash.matches(Regex("[a-f0-9]{64}"))) {
                "元ファイルのSHA-256情報が正しくありません"
            }

            val root = resolveStorageRoot()
            val gameFolder = ensureDirectory(root, AMONG_US_PACKAGE)
            val bepinexFolder = ensureDirectory(gameFolder, "BepInEx")
            val pluginsFolder = ensureDirectory(bepinexFolder, "plugins")
            val destinationName = sanitizeDllName(file.displayName)

            val existing = pluginsFolder.findFile(destinationName)
            if (existing != null) {
                val existingHash = hashDocument(existing.uri)
                require(existingHash == expectedHash) {
                    "同名DLLがすでにあります。既存ファイルを確認してから再導入してください"
                }
                return@withContext "同じDLLはすでにFusionCoreへ導入済みです"
            }

            val destination = pluginsFolder.createFile("application/octet-stream", destinationName)
                ?: error("FusionCoreのpluginsフォルダーにファイルを作成できません")

            try {
                val copiedHash = copyFileAndHash(source, destination.uri)
                require(copiedHash == expectedHash) {
                    "コピー後のSHA-256が一致しません。安全のためコピー先を削除しました"
                }
                val destinationHash = hashDocument(destination.uri)
                require(destinationHash == expectedHash) {
                    "保存先ファイルの検証に失敗しました。安全のためコピー先を削除しました"
                }
            } catch (error: Throwable) {
                val removed = runCatching { destination.delete() }.getOrDefault(false)
                if (!removed) {
                    throw IllegalStateException(
                        "コピーに失敗し、途中ファイルを削除できませんでした。FusionCore/plugins/${destinationName} を確認してください。",
                        error
                    )
                }
                throw error
            }

            "FusionCoreへ導入しました：$destinationName"
        }

    /**
     * Installs a ZIP containing managed .NET plugins and their relative resource files.
     * All DLLs are validated before any file is copied. The package is deployed into its own
     * BepInEx/plugins subfolder, which BepInEx scans recursively.
     */
    suspend fun installManagedPackage(file: ImportedFile): String = withContext(Dispatchers.IO) {
        require(file.fileType.equals("ZIP", ignoreCase = true)) {
            "FusionCoreへのパッケージ導入はZIPファイルに対応しています"
        }
        require(file.sizeBytes in 1L..MAX_PACKAGE_ARCHIVE_BYTES) {
            "MOD ZIPのサイズが上限（512MB）を超えています"
        }
        val source = File(file.storedPath)
        require(source.isFile && source.length() == file.sizeBytes) {
            "元のMOD ZIPが見つからないか、サイズが一致しません"
        }
        val expectedArchiveHash = file.sha256.lowercase()
        require(expectedArchiveHash.matches(Regex("[a-f0-9]{64}"))) {
            "元ZIPのSHA-256情報が正しくありません"
        }
        require(hashFile(source) == expectedArchiveHash) {
            "取り込み後にZIPが変更された可能性があります。もう一度取り込んでください"
        }

        val workspace = File(context.cacheDir, "fusioncore-package-" + UUID.randomUUID())
        val prepared = FusionCorePackageArchive.prepare(source, workspace)
        try {
            require(hashFile(source) == expectedArchiveHash) {
                "ZIPの読み取り中に元ファイルが変更されました。もう一度取り込んでください"
            }
            val root = resolveStorageRoot()
            val gameFolder = ensureDirectory(root, AMONG_US_PACKAGE)
            val bepinexFolder = ensureDirectory(gameFolder, "BepInEx")
            val pluginsFolder = ensureDirectory(bepinexFolder, "plugins")
            val packageName = createPackageFolderName(file.displayName, expectedArchiveHash)
            val existingPackage = pluginsFolder.findFile(packageName)
            require(existingPackage == null || existingPackage.isDirectory) {
                "同名の導入先ファイルがあります：$packageName"
            }

            val packageFolder = existingPackage
                ?: pluginsFolder.createDirectory(packageName)
                ?: error("FusionCoreのpluginsフォルダーにMOD用フォルダーを作成できません")
            val createdPackageFolder = existingPackage == null
            val createdFiles = mutableListOf<Pair<DocumentFile, String>>()
            val createdDirectories = mutableListOf<Pair<DocumentFile, String>>()
            var newlyInstalledFiles = 0
            try {
                prepared.files.forEach { item ->
                    val pathSegments = item.relativePath.split('/')
                    var destinationDirectory = packageFolder
                    var relativeDirectory = ""
                    pathSegments.dropLast(1).forEach { segment ->
                        relativeDirectory = if (relativeDirectory.isEmpty()) segment else "$relativeDirectory/$segment"
                        val existingDirectory = destinationDirectory.findFile(segment)
                        if (existingDirectory != null) {
                            require(existingDirectory.isDirectory) {
                                "導入先にフォルダー以外の同名項目があります：$relativeDirectory"
                            }
                            destinationDirectory = existingDirectory
                        } else {
                            val createdDirectory = destinationDirectory.createDirectory(segment)
                                ?: error("FusionCoreの保存先フォルダーを作成できません：$relativeDirectory")
                            createdDirectories += createdDirectory to relativeDirectory
                            destinationDirectory = createdDirectory
                        }
                    }
                    val destinationName = pathSegments.last()
                    val existingFile = destinationDirectory.findFile(destinationName)

                    if (existingFile != null) {
                        require(existingFile.isFile && hashDocument(existingFile.uri) == item.sha256) {
                            "導入先ファイルが同名で内容も異なります。上書きせず停止しました：${item.relativePath}"
                        }
                        return@forEach
                    }

                    val destination = destinationDirectory.createFile("application/octet-stream", destinationName)
                        ?: error("FusionCoreの保存先を作成できません：${item.relativePath}")
                    createdFiles += destination to item.relativePath
                    val copiedHash = copyFileAndHash(item.localFile, destination.uri)
                    require(copiedHash == item.sha256 && hashDocument(destination.uri) == item.sha256) {
                        "コピー後の検証に失敗しました：${item.relativePath}"
                    }
                    newlyInstalledFiles++
                }
            } catch (error: Throwable) {
                val cleanupFailures = mutableListOf<String>()
                createdFiles.asReversed().forEach { (document, relativePath) ->
                    val removed = runCatching { document.delete() }.getOrDefault(false)
                    if (!removed) cleanupFailures += relativePath
                }
                createdDirectories.asReversed().forEach { (document, relativePath) ->
                    val removed = runCatching { document.delete() }.getOrDefault(false)
                    if (!removed) cleanupFailures += "$relativePath/"
                }
                if (createdPackageFolder) {
                    val removed = runCatching { packageFolder.delete() }.getOrDefault(false)
                    if (!removed) cleanupFailures += "$packageName/"
                }
                if (cleanupFailures.isNotEmpty()) {
                    throw IllegalStateException(
                        "導入に失敗し、一部の途中ファイルを削除できませんでした。FusionCore/plugins内を確認してください：${cleanupFailures.joinToString("、")}",
                        error
                    )
                }
                throw error
            }

            if (newlyInstalledFiles == 0) {
                "このMOD ZIPはすでに導入済みです（DLL ${prepared.managedDllCount}件）"
            } else {
                "FusionCoreへMODパッケージを導入しました：DLL ${prepared.managedDllCount}件 / 新規ファイル ${newlyInstalledFiles}件"
            }
        } finally {
            workspace.deleteRecursively()
        }
    }

    private fun resolveStorageRoot(): DocumentFile {
        val storedTreeUri = preferences.getString(KEY_STORAGE_TREE_URI, null)
            ?: error("先にホーム画面でFusionCoreフォルダーを指定してください")
        val treeUri = Uri.parse(storedTreeUri)
        val hasPermission = context.contentResolver.persistedUriPermissions.any {
            it.uri == treeUri && it.isReadPermission && it.isWritePermission
        }
        require(hasPermission) {
            "FusionCoreフォルダーへのアクセス権が失われています。保存先を再指定してください"
        }
        val root = DocumentFile.fromTreeUri(context, treeUri)
            ?: error("FusionCoreフォルダーを開けません。保存先を再指定してください")
        val documentId = runCatching { DocumentsContract.getTreeDocumentId(treeUri).trimEnd('/') }.getOrNull()
        require(
            root.isDirectory && root.canWrite() &&
                root.name.equals(FUSION_CORE_FOLDER, ignoreCase = true) &&
                documentId.equals("primary:$FUSION_CORE_FOLDER", ignoreCase = true)
        ) {
            "Android内部ストレージ直下のFusionCoreフォルダーに書き込めません。保存先を再指定してください"
        }
        return root
    }

    private fun findDocument(root: DocumentFile, relativePath: String): DocumentFile? {
        val segments = relativePath.split('/')
        if (segments.isEmpty() || segments.any { it.isBlank() || it == "." || it == ".." }) return null
        var current = root
        for (segment in segments.dropLast(1)) {
            current = current.findFile(segment)?.takeIf { it.isDirectory } ?: return null
        }
        return current.findFile(segments.last())
    }

    private fun createPackageFolderName(displayName: String, archiveHash: String): String {
        val base = displayName.substringBeforeLast('.')
            .map { character ->
                if (character.isLetterOrDigit() || character == '.' || character == '_' || character == '-') {
                    character
                } else {
                    '_'
                }
            }
            .joinToString("")
            .take(64)
            .trim('_')
            .ifBlank { "AndroidMod" }
        return base + "-" + archiveHash.take(8)
    }

    private fun hashFile(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE * 8)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count > 0) digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun ensureDirectory(parent: DocumentFile, name: String): DocumentFile {
        val existing = parent.findFile(name)
        if (existing != null) {
            require(existing.isDirectory) { "保存先にフォルダー以外の同名ファイルがあります：$name" }
            return existing
        }
        return parent.createDirectory(name)
            ?: error("保存先フォルダーを作成できません：$name")
    }

    private fun sanitizeDllName(value: String): String {
        val safe = value
            .replace(Regex("[\\p{Cntrl}/\\\\]"), "_")
            .trim()
            .take(140)
        require(safe.endsWith(".dll", ignoreCase = true) && safe != ".dll") {
            "安全なDLLファイル名を作成できません"
        }
        return safe
    }

    private fun copyFileAndHash(source: File, destinationUri: Uri): String {
        val output = context.contentResolver.openOutputStream(destinationUri, "w")
            ?: error("FusionCoreの保存先ファイルを開けません")
        val digest = MessageDigest.getInstance("SHA-256")
        var copied = 0L
        output.use { target ->
            File(source.absolutePath).inputStream().use { input ->
                copyAndDigest(input, target, digest) { count -> copied += count }
                target.flush()
            }
        }
        require(copied == source.length()) { "DLLのコピー中にサイズが変化しました" }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun copyAndDigest(
        input: InputStream,
        output: OutputStream,
        digest: MessageDigest,
        onBytes: (Int) -> Unit
    ) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE * 8)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (count == 0) continue
            output.write(buffer, 0, count)
            digest.update(buffer, 0, count)
            onBytes(count)
        }
    }

    private fun hashDocument(uri: Uri): String {
        val input = context.contentResolver.openInputStream(uri)
            ?: error("保存先のDLLを読み取れません")
        val digest = MessageDigest.getInstance("SHA-256")
        input.use { source ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE * 8)
            while (true) {
                val count = source.read(buffer)
                if (count < 0) break
                if (count > 0) digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun launchPackage(packageName: String): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun installedPackageInfo(packageName: String): PackageInfo? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(
                packageName,
                PackageManager.PackageInfoFlags.of(0)
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(packageName, 0)
        }
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: SecurityException) {
        null
    }

    companion object {
        const val FUSION_CORE_PACKAGE = "dev.allofus.fusioncore"
        const val FUSION_CORE_RELEASES_URL = "https://github.com/All-Of-Us-Mods/FusionCore/releases"
        const val AMONG_US_PACKAGE = "com.innersloth.spacemafia"
        private const val FUSION_CORE_FOLDER = "FusionCore"
        private const val PREFERENCES_NAME = "fusion_core_integration"
        private const val KEY_STORAGE_TREE_URI = "storage_tree_uri"
        private const val MAX_PLUGIN_BYTES = 128L * 1024L * 1024L
        private const val MAX_PACKAGE_ARCHIVE_BYTES = 512L * 1024L * 1024L
    }
}
