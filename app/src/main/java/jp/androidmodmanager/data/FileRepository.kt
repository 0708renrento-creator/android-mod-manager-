package jp.androidmodmanager.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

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
                return@withContext preserveIncomingAumodClassification(duplicate, displayName)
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
                val racedDuplicate = dao.findByHash(hash)
                if (racedDuplicate != null) {
                    return@withContext preserveIncomingAumodClassification(racedDuplicate, displayName)
                }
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
        val seenEntries = mutableSetOf<String>()
        val maxEntries = 10_000
        val maxExpandedBytes = 512L * 1024L * 1024L

        try {
            ZipInputStream(BufferedInputStream(FileInputStream(source))).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    entryCount++
                    require(entryCount <= maxEntries) { "ZIP内のファイル数が上限を超えています" }

                    val rawName = entry.name.replace('\\', '/')
                    val normalized = if (entry.isDirectory || rawName.endsWith('/')) {
                        rawName.trimEnd('/')
                    } else {
                        rawName
                    }
                    require(normalized.isNotBlank() && !normalized.startsWith('/')) {
                        "不正なZIPパスを検出しました"
                    }
                    require(!Regex("^[A-Za-z]:").containsMatchIn(normalized)) {
                        "不正なZIPパスを検出しました"
                    }
                    val segments = normalized.split('/')
                    require(segments.none { it.isBlank() || it == "." || it == ".." }) {
                        "不正なZIPパスを検出しました"
                    }
                    require(seenEntries.add(normalized.lowercase(Locale.ROOT))) {
                        "ZIP内に重複するファイルパスがあります：$normalized"
                    }

                    val destination = File(canonicalRoot, normalized).canonicalFile
                    val rootPrefix = canonicalRoot.path + File.separator
                    require(destination.path == canonicalRoot.path || destination.path.startsWith(rootPrefix)) {
                        "展開先の外を指すZIPパスを検出しました"
                    }

                    if (entry.isDirectory) {
                        check(destination.mkdirs() || destination.isDirectory) { "フォルダーを作成できません" }
                        require(zip.read() == -1) { "ZIP内のフォルダー項目にファイルデータが含まれています" }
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

    fun observeProfiles(): Flow<List<ModProfile>> = dao.observeProfiles()

    fun observeProfileFileIds(profileId: String): Flow<List<String>> =
        dao.observeProfileFileIds(profileId)

    suspend fun createProfile(name: String): ModProfile = withContext(Dispatchers.IO) {
        val cleaned = name.trim().take(40)
        require(cleaned.isNotBlank()) { "プロファイル名を入力してください" }
        val now = System.currentTimeMillis()
        val profile = ModProfile(
            id = UUID.randomUUID().toString(),
            name = cleaned,
            createdAt = now,
            updatedAt = now,
            isActive = false
        )
        dao.insertProfile(profile)
        profile
    }

    suspend fun activateProfile(profileId: String) = withContext(Dispatchers.IO) {
        require(dao.findProfile(profileId) != null) { "プロファイルが見つかりません" }
        dao.clearActiveProfiles()
        dao.markProfileActive(profileId, System.currentTimeMillis())
    }

    suspend fun deleteProfile(profileId: String) = withContext(Dispatchers.IO) {
        val profile = dao.findProfile(profileId) ?: return@withContext
        dao.deleteProfile(profile)
    }

    suspend fun addFileToProfile(profileId: String, fileId: String) = withContext(Dispatchers.IO) {
        require(dao.findProfile(profileId) != null) { "プロファイルが見つかりません" }
        require(dao.findById(fileId) != null) { "ファイルが見つかりません" }
        dao.addProfileFile(ProfileFile(profileId, fileId, System.currentTimeMillis()))
    }

    suspend fun removeFileFromProfile(profileId: String, fileId: String) = withContext(Dispatchers.IO) {
        dao.removeProfileFile(profileId, fileId)
    }

    suspend fun backupProfileToUri(profileId: String, destination: Uri) = withContext(Dispatchers.IO) {
        val profile = dao.findProfile(profileId) ?: error("プロファイルが見つかりません")
        val links = dao.getProfileFiles(profileId)
        val records = links.map { link ->
            dao.findById(link.fileId) ?: error("プロファイル内のファイルが見つかりません")
        }
        require(records.size <= MAX_BACKUP_ITEMS) { "バックアップ対象が上限を超えています" }
        val expectedTotalBytes = records.fold(0L) { total, record ->
            require(record.sizeBytes in 0L..MAX_IMPORT_BYTES) { "バックアップ元のファイルサイズ情報が正しくありません" }
            require(record.sha256.matches(Regex("[a-fA-F0-9]{64}"))) { "バックアップ元のハッシュ情報が正しくありません" }
            val next = Math.addExact(total, record.sizeBytes)
            require(next <= MAX_BACKUP_RESTORE_BYTES) {
                "バックアップ合計が復元上限（2GB）を超えています。ファイルを減らしてから作成してください。"
            }
            next
        }

        val manifestFiles = JSONArray()
        val archiveNames = records.map { record ->
            val safeName = sanitizeDisplayName(record.displayName)
            val archiveName = "files/" + record.id.replace("-", "") + "_" + safeName
            manifestFiles.put(
                JSONObject()
                    .put("entry", archiveName)
                    .put("displayName", safeName)
                    .put("mimeType", record.mimeType ?: JSONObject.NULL)
                    .put("sizeBytes", record.sizeBytes)
                    .put("sha256", record.sha256)
                    .put("fileType", record.fileType)
            )
            archiveName
        }

        val manifest = JSONObject()
            .put("format", BACKUP_FORMAT)
            .put("version", BACKUP_VERSION)
            .put("profileName", profile.name)
            .put("createdAt", System.currentTimeMillis())
            .put("files", manifestFiles)

        val rawOutput = context.contentResolver.openOutputStream(destination, "w")
            ?: error("保存先ファイルを開けませんでした")
        try {
            ZipOutputStream(BufferedOutputStream(rawOutput)).use { zip ->
                zip.putNextEntry(ZipEntry(BACKUP_MANIFEST))
                zip.write(manifest.toString().toByteArray(Charsets.UTF_8))
                zip.closeEntry()

                var copiedTotalBytes = 0L
                records.forEachIndexed { index, record ->
                    val source = File(record.storedPath)
                    require(source.isFile) { "バックアップ元ファイルが見つかりません" }
                    zip.putNextEntry(ZipEntry(archiveNames[index]))
                    FileInputStream(source).use { input ->
                        copiedTotalBytes += VerifiedBackupCopy.copyAndVerify(
                            input = input,
                            output = zip,
                            expectedSize = record.sizeBytes,
                            expectedSha256 = record.sha256,
                            maxBytes = expectedTotalBytes - copiedTotalBytes
                        )
                    }
                    zip.closeEntry()
                }
                require(copiedTotalBytes == expectedTotalBytes) {
                    "バックアップ元ファイルの合計サイズが一致しません"
                }
            }
        } catch (error: Throwable) {
            runCatching { context.contentResolver.delete(destination, null, null) }
            throw error
        }
    }

    suspend fun restoreProfileBackupFromUri(uri: Uri): ProfileRestoreResult = withContext(Dispatchers.IO) {
        val input = context.contentResolver.openInputStream(uri)
            ?: error("バックアップファイルを開けませんでした")
        val importDir = File(context.filesDir, "imports").apply {
            check(mkdirs() || isDirectory) { "保存先フォルダーを作成できません" }
        }
        val temporaryFiles = mutableListOf<File>()
        val newStoredFiles = mutableListOf<File>()
        val newRecords = mutableListOf<ImportedFile>()
        val profileRecords = mutableListOf<ImportedFile>()
        val stagedByHash = mutableMapOf<String, ImportedFile>()
        var createdProfile: ModProfile? = null
        var reusedCount = 0
        var totalBytes = 0L
        var restoredProfileName = "復元プロファイル"

        try {
            ZipInputStream(BufferedInputStream(input)).use { zip ->
                val first = zip.nextEntry ?: error("空のバックアップです")
                require(first.name == BACKUP_MANIFEST) { "バックアップ形式が正しくありません" }
                val manifestBytes = readZipEntryLimited(zip, MAX_BACKUP_MANIFEST_BYTES)
                zip.closeEntry()

                val manifest = JSONObject(manifestBytes.toString(Charsets.UTF_8))
                require(manifest.optString("format") == BACKUP_FORMAT) { "このバックアップ形式には対応していません" }
                require(manifest.optInt("version", -1) == BACKUP_VERSION) {
                    "未対応のバックアップ版数です。新しいアプリで作成されたバックアップか確認してください。"
                }
                restoredProfileName = sanitizeProfileName(manifest.optString("profileName", "復元プロファイル"))
                val items = manifest.optJSONArray("files") ?: error("バックアップ一覧がありません")
                require(items.length() <= MAX_BACKUP_ITEMS) { "バックアップ内の項目数が上限を超えています" }

                val expected = linkedMapOf<String, JSONObject>()
                for (index in 0 until items.length()) {
                    val item = items.getJSONObject(index)
                    val entryName = item.optString("entry")
                    require(isSafeBackupEntryPath(entryName)) { "バックアップ内に不正なファイルパスがあります" }
                    require(expected.put(entryName, item) == null) { "バックアップ一覧に重複があります" }
                    val size = item.optLong("sizeBytes", -1L)
                    require(size in 0L..MAX_IMPORT_BYTES) { "バックアップ内のファイルサイズが上限を超えています" }
                    val hash = item.optString("sha256")
                    require(hash.matches(Regex("[a-fA-F0-9]{64}"))) { "バックアップのハッシュ情報が正しくありません" }
                }

                val seen = mutableSetOf<String>()
                while (true) {
                    val entry = zip.nextEntry ?: break
                    require(!entry.isDirectory) { "バックアップに予期しないフォルダーがあります" }
                    require(seen.add(entry.name)) { "バックアップ内に重複したZIP項目があります" }
                    val item = expected[entry.name] ?: error("一覧にないファイルがバックアップに含まれています")
                    val displayName = sanitizeDisplayName(item.optString("displayName", "restored_file"))
                    val expectedSize = item.optLong("sizeBytes", -1L)
                    val expectedHash = item.optString("sha256").lowercase()
                    val id = UUID.randomUUID().toString()
                    val tempFile = File(importDir, id + ".restore.part")
                    temporaryFiles += tempFile
                    val extension = displayName.substringAfterLast('.', "").lowercase()
                        .takeIf { it.matches(Regex("[a-z0-9]{1,12}")) }
                    val storedName = id + (extension?.let { "." + it } ?: "")
                    val finalFile = File(importDir, storedName)
                    val digest = MessageDigest.getInstance("SHA-256")
                    var entryBytes = 0L

                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE * 8)
                        while (true) {
                            val read = zip.read(buffer)
                            if (read < 0) break
                            if (read == 0) continue
                            entryBytes += read
                            totalBytes += read
                            require(entryBytes <= MAX_IMPORT_BYTES && totalBytes <= MAX_BACKUP_RESTORE_BYTES) {
                                "バックアップの復元サイズが上限を超えています"
                            }
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                        }
                        output.fd.sync()
                    }

                    require(entryBytes == expectedSize) { "バックアップ内のファイルサイズが一致しません" }
                    val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
                    require(actualHash == expectedHash) { "バックアップ内のファイル検証に失敗しました" }

                    val duplicate = dao.findByHash(actualHash) ?: stagedByHash[actualHash]
                    if (duplicate != null) {
                        tempFile.delete()
                        reusedCount++
                        profileRecords += duplicate
                    } else {
                        check(tempFile.renameTo(finalFile)) { "復元ファイルを保存できませんでした" }
                        temporaryFiles.remove(tempFile)
                        newStoredFiles += finalFile
                        val restored = ImportedFile(
                            id = id,
                            displayName = displayName,
                            storedPath = finalFile.absolutePath,
                            mimeType = item.optString("mimeType").takeIf { it.isNotBlank() && it != "null" },
                            sizeBytes = entryBytes,
                            sha256 = actualHash,
                            importedAt = System.currentTimeMillis(),
                            fileType = classifyFile(displayName)
                        )
                        stagedByHash[actualHash] = restored
                        newRecords += restored
                        profileRecords += restored
                    }
                    zip.closeEntry()
                }

                require(seen.size == expected.size) { "バックアップに不足しているファイルがあります" }
            }

            val now = System.currentTimeMillis()
            val restoredProfile = ModProfile(
                id = UUID.randomUUID().toString(),
                name = (restoredProfileName + " (復元)").take(40),
                createdAt = now,
                updatedAt = now,
                isActive = false
            )
            dao.insertProfile(restoredProfile)
            createdProfile = restoredProfile

            newRecords.forEach { record ->
                dao.insert(record)
            }
            profileRecords.distinctBy { it.id }.forEach { record ->
                dao.addProfileFile(ProfileFile(restoredProfile.id, record.id, now))
            }

            ProfileRestoreResult(
                profileId = restoredProfile.id,
                profileName = restoredProfile.name,
                restoredFiles = newRecords.size,
                reusedFiles = reusedCount,
                totalFiles = profileRecords.distinctBy { it.id }.size
            )
        } catch (error: Throwable) {
            createdProfile?.let { profile -> runCatching { dao.deleteProfile(profile) } }
            if (newRecords.isNotEmpty()) runCatching { dao.deleteAll(newRecords) }
            newStoredFiles.forEach { it.delete() }
            temporaryFiles.forEach { it.delete() }
            throw error
        }
    }

    private fun readZipEntryLimited(zip: ZipInputStream, limit: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val read = zip.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            total += read
            require(total <= limit) { "バックアップの管理情報が大きすぎます" }
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private fun isSafeBackupEntryPath(path: String): Boolean {
        if (!path.startsWith("files/") || path.startsWith("/") || path.contains('\\')) return false
        val segments = path.split('/')
        return segments.size >= 2 && segments.none { it.isBlank() || it == "." || it == ".." }
    }

    private fun sanitizeProfileName(value: String): String {
        return value.replace(Regex("[\\p{Cntrl}]"), "").trim().take(32).ifBlank { "復元プロファイル" }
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

    private suspend fun preserveIncomingAumodClassification(
        existing: ImportedFile,
        incomingDisplayName: String
    ): ImportedFile {
        if (classifyFile(incomingDisplayName) != "AUMOD" || existing.fileType == "AUMOD") {
            return existing
        }
        val updated = existing.copy(
            displayName = sanitizeDisplayName(incomingDisplayName),
            fileType = "AUMOD"
        )
        dao.update(updated)
        return updated
    }

    private fun classifyFile(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "zip" -> "ZIP"
        "aumod" -> "AUMOD"
        "apk" -> "APK"
        "dll" -> "DLL"
        "json" -> "JSON"
        "xml" -> "XML"
        "7z", "rar" -> "ARCHIVE"
        else -> "FILE"
    }

    companion object {
        private const val MAX_IMPORT_BYTES = 2L * 1024L * 1024L * 1024L
        private const val MAX_BACKUP_RESTORE_BYTES = 2L * 1024L * 1024L * 1024L
        private const val MAX_BACKUP_ITEMS = 10_000
        private const val MAX_BACKUP_MANIFEST_BYTES = 2 * 1024 * 1024
        private const val BACKUP_FORMAT = "android-mod-manager-backup"
        private const val BACKUP_VERSION = 1
        private const val BACKUP_MANIFEST = "backup-manifest.json"
    }
}
