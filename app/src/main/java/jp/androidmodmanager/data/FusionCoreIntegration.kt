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
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

data class FusionCoreStatus(
    val installed: Boolean,
    val versionName: String? = null,
    val storageRootConfigured: Boolean = false
)

/**
 * SAF-only bridge to FusionCore's documented external data layout.
 *
 * This class copies a user-selected managed DLL into
 * FusionCore/<Among Us package>/BepInEx/plugins. It never loads the DLL in this app.
 * FusionCore remains responsible for loading the plugin when the user launches the game.
 */
class FusionCoreIntegration(private val context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    fun checkStatus(): FusionCoreStatus {
        val info = installedPackageInfo(FUSION_CORE_PACKAGE)
        return FusionCoreStatus(
            installed = info != null,
            versionName = info?.versionName,
            storageRootConfigured = preferences.getString(KEY_STORAGE_TREE_URI, null) != null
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

        val documentName = runCatching {
            DocumentsContract.getTreeDocumentId(treeUri)
                .substringAfter(':')
                .trimEnd('/')
                .substringAfterLast('/')
        }.getOrNull()

        val isFusionCoreRoot =
            root.name.equals(FUSION_CORE_FOLDER, ignoreCase = true) ||
                documentName.equals(FUSION_CORE_FOLDER, ignoreCase = true)
        require(isFusionCoreRoot) {
            "Android内部ストレージ内の「FusionCore」フォルダーを選択してください"
        }

        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        context.contentResolver.takePersistableUriPermission(treeUri, flags)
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

            val storedTreeUri = preferences.getString(KEY_STORAGE_TREE_URI, null)
                ?: error("先にホーム画面でFusionCoreフォルダーを指定してください")
            val treeUri = Uri.parse(storedTreeUri)
            val root = DocumentFile.fromTreeUri(context, treeUri)
                ?: error("FusionCoreフォルダーへのアクセス権が失われています。保存先を再指定してください")
            require(root.isDirectory && root.canWrite()) {
                "FusionCoreフォルダーに書き込めません。保存先を再指定してください"
            }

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
                destination.delete()
                throw error
            }

            "FusionCoreへ導入しました：$destinationName"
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
        File(source.absolutePath).inputStream().use { input ->
            output.use { target ->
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
    }
}
