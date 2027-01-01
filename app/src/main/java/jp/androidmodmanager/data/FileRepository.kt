package jp.androidmodmanager.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream

class FileRepository(
    private val context: Context,
    private val dao: ImportedFileDao
) {
    fun observeFiles(): Flow<List<ImportedFile>> = dao.observeAll()

    fun observeMetadata(): Flow<List<ModMetadata>> = dao.observeMetadata()

    suspend fun analyzeFile(fileId: String): ModMetadata = withContext(Dispatchers.IO) {
        val source = dao.findById(fileId) ?: error("ファイルが見つかりません")
        ModAnalyzer(context).analyze(source).also { dao.saveMetadata(it) }
    }

    suspend fun importFromUri(uri: Uri): ImportedFile = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val meta = queryDisplayInfo(uri)
        val declaredSize = meta.second
        require(declaredSize == null || declaredSize <= MAX_IMPORT_BYTES) {
            "1ファイルあたりの取り込み上限（2GB）を超えています"
        }
        val displayName = sanitizeDisplayName(meta.first)
        val mimeType = resolver.getType(uri)
        val id = UUID.randomUUID().toString()
        val importDir = File(context.filesDir, "imports").apply {
            check(mkdirs() || isDirectory) { "保存先フォルダーを作成できません" }
        }
        val tempFile = File(importDir, "$id.part")
        val extension = displayName.substringAfterLast('.', "").lowercase()
            .takeIf { it.matches(Regex("[a-z0-9]{1,12}")) }
        val finalName = id + (extension?.let { ".$it" } ?: "")
        val finalFile = File(importDir, finalName)

        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var byteCount = 0L
            val input = resolver.openInputStream(uri)
                ?: error("選択したファイルを読み込めませんでした")
            input.use { source ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE * 8)
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        byteCount += read
                        require(byteCount <= MAX_IMPORT_BYTES) { "1ファイルあたりの取り込み上限（2GB）を超えています" }
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                    }
                    output.fd.sync()
                }
            }

            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            val duplicate = dao.findByHash(hash)
            if (duplicate != null) {
                tempFile.delete()
                return@withContext duplicate
            }

            check(tempFile.renameTo(finalFile)) { "ファイルを保存できませんでした" }
            val record = ImportedFile(
                id = id,
                displayName = displayName,
                storedPath = finalFile.absolutePath,
                mimeType = mimeType,
                sizeBytes = byteCount,
                sha256 = hash,
                importedAt = System.currentTimeMillis(),
                fileType = classifyFile(displayName)
            )
            try {
                dao.insert(record)
            } catch (error: Throwable) {
                finalFile.delete()
                throw error
            }
            record
        } catch (error: Throwable) {
            tempFile.delete()
            finalFile.delete()
            throw error
        }
    }

    suspend fun extractZip(fileId: String): File = withContext(Dispatchers.IO) {
        val record = dao.findById(fileId) ?: error("ファイルが見つかりません")
        require(record.fileType == "ZIP") { "ZIPファイルではありません" }
        val source = File(record.storedPath)
        require(source.isFile) { "元のZIPファイルが見つかりません" }
        record.extractedPath?.let { previous ->
            val existing = File(previous).canonicalFile
            val extractedRoot = File(context.filesDir, "extracted").canonicalFile
            if (existing.isDirectory && existing.path.startsWith(extractedRoot.path + File.separator)) {
                return@withContext existing
            }
        }

        val outputRoot = File(
            File(context.filesDir, "extracted"),
            "${record.id}_${System.currentTimeMillis()}"
        )
        check(outputRoot.mkdirs() || outputRoot.isDirectory) { "展開先を作成できません" }
        val canonicalRoot = outputRoot.canonicalFile
        var entryCount = 0
        var totalBytes = 0L
        val maxEntries = 10_000
        val maxExpandedBytes = 512L * 1024L * 1024L

        try {
            ZipInputStream(BufferedInputStream(FileInputStream(source))).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    entryCount++
                    require(entryCount <= maxEntries) { "ZIP内のファイル数が上限を超えています" }

                    val normalized = entry.name.replace('\\', '/')
                    require(!normalized.startsWith('/')) { "不正なZIPパスを検出しました" }
                    require(!Regex("^[A-Za-z]:").containsMatchIn(normalized)) {
                        "不正なZIPパスを検出しました"
                    }
                    require(normalized.split('/').none { it == ".." }) {
                        "不正なZIPパスを検出しました"
                    }
                    if (normalized.isBlank()) {
                        zip.closeEntry()
                        continue
                    }

                    val destination = File(canonicalRoot, normalized).canonicalFile
                    val rootPrefix = canonicalRoot.path + File.separator
                    require(destination.path == canonicalRoot.path || destination.path.startsWith(rootPrefix)) {
                        "展開先の外を指すZIPパスを検出しました"
                    }

                    if (entry.isDirectory) {
                        check(destination.mkdirs() || destination.isDirectory) { "フォルダーを作成できません" }
                    } else {
                        destination.parentFile?.let { parent ->
                            check(parent.mkdirs() || parent.isDirectory) { "展開先を作成できません" }
                        }
                        FileOutputStream(destination).use { output ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE * 8)
                            while (true) {
                                val read = zip.read(buffer)
                                if (read < 0) break
                                if (read == 0) continue
                                totalBytes += read
                                require(totalBytes <= maxExpandedBytes) {
                                    "展開サイズが512MBの上限を超えています"
                                }
                                output.write(buffer, 0, read)
                            }
                        }
                    }
                    zip.closeEntry()
                }
            }
            dao.update(record.copy(extractedPath = outputRoot.absolutePath))
            outputRoot
        } catch (error: Throwable) {
            outputRoot.deleteRecursively()
            throw error
        }
    }

    suspend fun exportToUri(fileId: String, destination: Uri) = withContext(Dispatchers.IO) {
        val record = dao.findById(fileId) ?: error("ファイルが見つかりません")
        val source = File(record.storedPath)
        require(source.isFile) { "保存元ファイルが見つかりません" }
        val output = context.contentResolver.openOutputStream(destination, "w")
            ?: error("保存先ファイルを開けませんでした")
        FileInputStream(source).use { input ->
            output.use { target ->
                input.copyTo(target, DEFAULT_BUFFER_SIZE * 8)
                target.flush()
            }
        }
    }

    suspend fun deleteFile(fileId: String) = withContext(Dispatchers.IO) {
        val record = dao.findById(fileId) ?: return@withContext
        File(record.storedPath).delete()
        record.extractedPath?.let { path ->
            val extractedRoot = File(context.filesDir, "extracted").canonicalFile
            val target = File(path).canonicalFile
            if (target.path.startsWith(extractedRoot.path + File.separator)) {
                target.deleteRecursively()
            }
        }
        dao.delete(record)
    }

    private fun queryDisplayInfo(uri: Uri): Pair<String, Long?> {
        var name = "imported_file"
        var size: Long? = null
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIndex >= 0) name = cursor.getString(nameIndex) ?: name
                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
                }
            }
        return name to size
    }

    private fun sanitizeDisplayName(value: String): String {
        val cleaned = value.replace(Regex("[\\p{Cntrl}/\\\\]"), "_").trim()
        return cleaned.take(180).ifBlank { "imported_file" }
    }

    private fun classifyFile(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "zip" -> "ZIP"
        "apk" -> "APK"
        "dll" -> "DLL"
        "json" -> "JSON"
        "xml" -> "XML"
        "7z", "rar" -> "ARCHIVE"
        else -> "FILE"
    }

    companion object {
        private const val MAX_IMPORT_BYTES = 2L * 1024L * 1024L * 1024L
    }
}
