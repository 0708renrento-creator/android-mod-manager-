package jp.androidmodmanager.data

import android.content.Context
import android.content.ContentResolver
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import dev.allofus.fusioncore.tools.RuntimeEvidence
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.Locale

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

    /** Static checks for FusionCore's public launcher path; no game or plugin code is loaded. */
    suspend fun inspectLaunchPreflight(): FusionCoreLaunchPreflightReport = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val fusionInstalled = installedPackageInfo(FUSION_CORE_PACKAGE) != null
        val gameInstalled = installedPackageInfo(AMONG_US_PACKAGE) != null
        val appInfo = if (gameInstalled) installedApplicationInfo(AMONG_US_PACKAGE) else null
        val apkPaths = buildList {
            appInfo?.sourceDir?.takeIf(String::isNotBlank)?.let(::add)
            appInfo?.splitSourceDirs?.filter(String::isNotBlank)?.forEach(::add)
        }.distinct()
        val scan = GameIl2CppAbiInspector.inspectApkPaths(apkPaths)
        val scanNote = buildList {
            if (scan.scannedArchiveCount == 0) add("Among UsのAPKを読み取れませんでした。")
            if (scan.unreadableArchives.isNotEmpty()) add("読み取れないAPK：" + scan.unreadableArchives.joinToString(" / "))
            if (scan.wasTruncated) add("APK内のエントリー数が検査上限を超えました。")
        }.joinToString(" ").takeIf(String::isNotBlank)
        FusionCoreLaunchPreflightAnalyzer.analyze(
            FusionCoreLaunchPreflightEvidence(
                fusionCoreInstalled = fusionInstalled,
                fusionCoreLauncherAvailable = runCatching { pm.getLaunchIntentForPackage(FUSION_CORE_PACKAGE) != null }.getOrDefault(false),
                gameInstalled = gameInstalled,
                gameLauncherAvailable = runCatching { pm.getLaunchIntentForPackage(AMONG_US_PACKAGE) != null }.getOrDefault(false),
                androidApiLevel = Build.VERSION.SDK_INT,
                deviceAbis = Build.SUPPORTED_ABIS.toList(),
                gameIl2CppAbis = scan.detectedAbis,
                gameApkScanComplete = scan.isComplete,
                gameApkScanNote = scanNote,
                storageRootConfigured = runCatching { resolveStorageRoot() }.isSuccess,
                selectorActivityExported = exportedActivity(
                    FUSION_CORE_PACKAGE,
                    "dev.allofus.fusioncore.SelectorActivity"
                ),
                bootstrapActivityExported = exportedActivity(
                    FUSION_CORE_PACKAGE,
                    "dev.allofus.fusioncore.BootstrapActivity"
                )
            )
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
            val coexistence = coexistenceFor(
                incoming = FusionCoreModSnapshot.fromMetadata(metadata, listOf(destinationName)),
                skipRootPath = destinationName
            )
            require(coexistence.issues.none { it.level == DiagnosticLevel.BLOCKING }) {
                "既存MODとの競合を検出したため導入を停止しました：\n" +
                    coexistence.issues.filter { it.level == DiagnosticLevel.BLOCKING }
                        .joinToString("\n") { it.title + "：" + it.message }
            }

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

            try {
                persistManagedInstall(
                    rootPath = destinationName,
                    displayName = file.displayName,
                    files = listOf(
                        FusionCoreManagedFile(
                            relativePath = destinationName,
                            sha256 = expectedHash,
                            sizeBytes = file.sizeBytes
                        )
                    ),
                    modSnapshot = FusionCoreModSnapshot.fromMetadata(metadata, listOf(destinationName))
                )
            } catch (error: Throwable) {
                val removed = runCatching { destination.delete() }.getOrDefault(false)
                if (!removed && destination.exists()) {
                    throw IllegalStateException(
                        "管理記録を保存できず、導入したDLLも削除できませんでした。FusionCore/plugins/$destinationName を確認してください。",
                        error
                    )
                }
                throw error
            }

            "FusionCoreへ導入しました：$destinationName"
        }

    /**
     * Reads managed assembly identities from FusionCore runtime folders and installed plugins.
     * This is metadata-only inspection: no DLL is loaded, executed, or modified.
     */
    suspend fun inspectAssemblyCompatibility(): FusionCoreAssemblyCompatibilityReport =
        withContext(Dispatchers.IO) {
            val root = resolveStorageRoot()
            val gameFolder = root.findFile(AMONG_US_PACKAGE)?.takeIf { it.isDirectory }
                ?: error("FusionCore内にAmong Usのゲームフォルダーが見つかりません")
            val bepinexFolder = gameFolder.findFile("BepInEx")?.takeIf { it.isDirectory }
                ?: error("FusionCore内にBepInExフォルダーが見つかりません")

            val runtimeAssemblies = mutableListOf<FusionCoreAssemblyIdentity>()
            val pluginAssemblies = mutableListOf<FusionCorePluginAssembly>()
            val uninspectedFiles = mutableListOf<String>()
            val searchedFolders = mutableListOf<String>()
            var runtimeDllsSeen = 0
            var pluginDllsSeen = 0
            var scannedDllCount = 0
            var visitedNodes = 0
            var remainingBytes = MAX_ASSEMBLY_SCAN_BYTES
            var scanTruncated = false
            var apiInventoryTruncated = false
            val apiInventoryBudget = FusionCoreApiInventoryBudget()

            fun scanFolder(folderName: String, isPluginFolder: Boolean) {
                val folder = bepinexFolder.findFile(folderName)?.takeIf { it.isDirectory }
                searchedFolders += "BepInEx/$folderName"
                if (folder == null) {
                    uninspectedFiles += "BepInEx/$folderName（フォルダー未検出）"
                    return
                }

                val treeUri = root.uri
                lateinit var visit: (FusionCoreScanDocument, String, Int) -> Unit
                visit = { node, relativePath, depth ->
                    if (visitedNodes >= MAX_ASSEMBLY_SCAN_NODES ||
                        scannedDllCount >= MAX_ASSEMBLY_SCAN_FILES ||
                        remainingBytes <= 0L
                    ) {
                        scanTruncated = true
                    } else if (depth > MAX_ASSEMBLY_SCAN_DEPTH) {
                        scanTruncated = true
                        uninspectedFiles += "$relativePath（フォルダー階層上限）"
                    } else {
                        visitedNodes++
                        when {
                            node.isFile && node.name.orEmpty().endsWith(".dll", ignoreCase = true) -> {
                                scannedDllCount++
                                if (isPluginFolder) pluginDllsSeen++ else runtimeDllsSeen++
                                val readLimit = minOf(
                                    MAX_ASSEMBLY_FILE_BYTES.toLong(),
                                    remainingBytes
                                ).toInt()
                                val bytes = try {
                                    readDocumentPrefix(node, treeUri, readLimit)
                                } catch (error: Exception) {
                                    uninspectedFiles += "$relativePath（読み取り失敗：${error.message ?: "不明"}）"
                                    ByteArray(0)
                                }
                                remainingBytes -= bytes.size.toLong()
                                val pe = ManagedAssemblyInspector.inspect(bytes)
                                if (pe.isPe && pe.managed == true) {
                                    val evidence = ManagedAssemblyMetadataInspector.inspect(bytes)
                                    val parsed = evidence.metadataParsed &&
                                        !evidence.assemblyName.isNullOrBlank() &&
                                        !evidence.assemblyVersion.isNullOrBlank()
                                    val retainApiSurface = when {
                                        !parsed || !evidence.apiSurfaceComplete -> false
                                        isPluginFolder -> apiInventoryBudget.tryReserve(evidence)
                                        else -> apiInventoryBudget.tryReserve(
                                            typeReferences = 0,
                                            memberReferences = 0,
                                            typeDefinitions = evidence.typeDefinitions
                                        )
                                    }
                                    if (parsed && !retainApiSurface) {
                                        val reason = if (!evidence.apiSurfaceComplete) {
                                            "DLL単体のAPI定義一覧が不完全です"
                                        } else {
                                            apiInventoryTruncated = true
                                            "FusionCore全体のAPI情報保持上限に達しました"
                                        }
                                        uninspectedFiles += "$relativePath（" + reason + "。API不在判定は省略）"
                                    }
                                    if (isPluginFolder) {
                                        pluginAssemblies += FusionCorePluginAssembly(
                                            fileName = node.name.orEmpty(),
                                            relativePath = relativePath,
                                            assemblyName = evidence.assemblyName,
                                            assemblyVersion = evidence.assemblyVersion,
                                            references = evidence.assemblyReferences,
                                            metadataParsed = parsed,
                                            typeReferences = if (retainApiSurface) evidence.typeReferences else emptyList(),
                                            memberReferences = if (retainApiSurface) evidence.memberReferences else emptyList(),
                                            typeDefinitions = if (retainApiSurface) evidence.typeDefinitions else emptyList(),
                                            apiSurfaceComplete = retainApiSurface,
                                            targetFrameworkMonikers = evidence.targetFrameworkMonikers,
                                            pinvokeMethodCount = evidence.pinvokeMethodCount
                                        )
                                    } else if (parsed) {
                                        runtimeAssemblies += FusionCoreAssemblyIdentity(
                                            name = evidence.assemblyName!!,
                                            version = evidence.assemblyVersion!!,
                                            relativePath = relativePath,
                                            isPlugin = false,
                                            typeDefinitions = if (retainApiSurface) evidence.typeDefinitions else emptyList(),
                                            apiSurfaceComplete = retainApiSurface
                                        )
                                    }
                                    if (!parsed) {
                                        uninspectedFiles += "$relativePath（Assemblyメタデータを完全に解析できません）"
                                    }
                                } else {
                                    if (isPluginFolder) {
                                        pluginAssemblies += FusionCorePluginAssembly(
                                            fileName = node.name.orEmpty(),
                                            relativePath = relativePath,
                                            assemblyName = null,
                                            assemblyVersion = null,
                                            references = emptyList(),
                                            metadataParsed = false
                                        )
                                    }
                                    uninspectedFiles += "$relativePath（managed PE DLLではないか、ヘッダーを確認できません）"
                                }
                                if ((node.sizeBytes > bytes.size.toLong() ||
                                        (node.sizeBytes < 0L && bytes.size >= readLimit)) &&
                                    bytes.size >= readLimit
                                ) {
                                    uninspectedFiles += "$relativePath（読み取り上限またはサイズ不明：${readLimit / (1024 * 1024)}MB）"
                                }
                            }
                            node.isDirectory -> {
                                val remainingNodes = (MAX_ASSEMBLY_SCAN_NODES - visitedNodes).coerceAtLeast(0)
                                val listing = runCatching { listChildrenBounded(node, treeUri, remainingNodes) }
                                    .getOrElse {
                                        uninspectedFiles += "$relativePath（一覧を取得できません）"
                                        null
                                    }
                                listing?.children?.forEach { child ->
                                    if (!scanTruncated) {
                                        val name = child.name.orEmpty()
                                        if (name.isNotBlank() && name != "." && name != ".." && '/' !in name && '\\' !in name) {
                                            visit(child, "$relativePath/$name", depth + 1)
                                        }
                                    }
                                }
                                if (listing?.truncated == true) {
                                    scanTruncated = true
                                    uninspectedFiles += "$relativePath（子項目数が走査上限を超えています）"
                                }
                            }
                        }
                    }
                }
                val folderNode = FusionCoreScanDocument(
                    documentId = DocumentsContract.getDocumentId(folder.uri),
                    name = folder.name,
                    mimeType = FusionCoreScanDocument.DIRECTORY_MIME_TYPE,
                    sizeBytes = -1L
                )
                visit(folderNode, "BepInEx/$folderName", 0)
            }

            scanFolder("core", isPluginFolder = false)
            scanFolder("interop", isPluginFolder = false)
            scanFolder("plugins", isPluginFolder = true)

            FusionCoreAssemblyCompatibilityAnalyzer.analyze(
                runtimeAssemblies = runtimeAssemblies,
                pluginAssemblies = pluginAssemblies,
                runtimeDllsSeen = runtimeDllsSeen,
                pluginDllsSeen = pluginDllsSeen,
                uninspectedFiles = uninspectedFiles,
                searchedFolders = searchedFolders,
                scanTruncated = scanTruncated || apiInventoryTruncated
            )
        }

    /**
     * Reads FusionCore's BepInEx disk log and the latest FusionCore crash report.
     * It never launches the game or modifies any log/configuration file.
     */
    suspend fun inspectRuntimeStatus(): FusionCoreRuntimeReport = withContext(Dispatchers.IO) {
        val root = resolveStorageRoot()
        val gameFolder = root.findFile(AMONG_US_PACKAGE)?.takeIf { it.isDirectory }
        val bepInExFolder = gameFolder?.findFile("BepInEx")?.takeIf { it.isDirectory }
        val treeUri = root.uri
        val logListing = bepInExFolder?.let {
            listDocumentFilesBounded(it, treeUri, MAX_RUNTIME_LOG_CANDIDATES)
        }
        val candidateLogs = logListing?.documents.orEmpty().filter { document ->
            val name = document.name.orEmpty()
            document.isFile && (
                name.equals("LogOutput.log", ignoreCase = true) ||
                    Regex("""LogOutput\.\d+\.log""", RegexOption.IGNORE_CASE).matches(name)
                )
        }
        val selectedLog = candidateLogs.maxByOrNull { it.lastModified() }
        val crashListing = listDocumentFilesBounded(root, treeUri, MAX_RUNTIME_LOG_CANDIDATES)
        val crashCandidates = crashListing.documents.filter { document ->
            val name = document.name.orEmpty()
            document.isFile && (
                Regex("""java_crash_\d+\.txt""", RegexOption.IGNORE_CASE).matches(name) ||
                    Regex("""exit_info_\d+\.txt""", RegexOption.IGNORE_CASE).matches(name)
                )
        }
        val selectedCrash = crashCandidates.maxByOrNull { it.lastModified() }
        val logText = selectedLog?.let { readDocumentTail(it, MAX_RUNTIME_LOG_BYTES) }?.let { value ->
            if (logListing?.truncated == true) "[ログ候補一覧を上限 ${MAX_RUNTIME_LOG_CANDIDATES} 件で打ち切りました。最新ファイルとは限りません。]\n$value" else value
        }
        val crashText = selectedCrash?.let { readDocumentTail(it, MAX_CRASH_LOG_BYTES) }?.let { value ->
            if (crashListing.truncated) "[クラッシュ候補一覧を上限 ${MAX_RUNTIME_LOG_CANDIDATES} 件で打ち切りました。最新ファイルとは限りません。]\n$value" else value
        }
        val report = FusionCoreRuntimeLogAnalyzer.analyze(
            logText = logText,
            sourceFileName = selectedLog?.name,
            lastModified = selectedLog?.lastModified(),
            crashLogName = selectedCrash?.name,
            crashLogText = crashText
        )
        val rawEvents = RuntimeEvidence.read(context)
        val parsedEvents = FusionCoreRuntimeEventParser.parse(rawEvents)
        val evidence = FusionCoreRuntimeLaunchEvidenceAnalyzer.analyze(
            rawEvents = rawEvents,
            logLastModifiedMs = selectedLog?.lastModified()?.takeIf { it > 0L },
            chainloaderComplete = report.startupComplete
        )
        val currentSessionEvents = evidence.sessionId?.let { sessionId ->
            parsedEvents.filter { it.sessionId == sessionId }.takeLast(MAX_RUNTIME_EVENT_EXCERPT)
        }.orEmpty()
        val evidenceDetail = buildString {
            append("内蔵ランタイム段階：").append(evidence.message)
            evidence.gameActivityClass?.let { append("\nゲームActivity：").append(it) }
            if (evidence.eventCount > 0) append("\n記録イベント数：").append(evidence.eventCount)
            if (currentSessionEvents.isNotEmpty()) {
                append("\n起動イベント時系列（最新").append(currentSessionEvents.size).append("件）：")
                currentSessionEvents.forEach { event ->
                    append("\n").append(event.type)
                    if (event.detail.isNotBlank()) append(" — ").append(event.detail)
                }
            }
        }
        report.copy(details = report.details + "\n" + evidenceDetail)
    }

    /**
     * Runs the same current-install-set compatibility check shown before deployment.
     * The archive hash is verified so the report belongs to the selected file.
     */
    suspend fun analyzeManagedPackage(
        file: ImportedFile,
        metadata: ModMetadata,
        installedGameVersion: String?
    ): FusionCoreDeploymentPreflight = withContext(Dispatchers.IO) {
        val isAumod = file.fileType.equals("AUMOD", ignoreCase = true)
        require(file.fileType.equals("ZIP", ignoreCase = true) || isAumod) {
            "FusionCoreのパッケージ導入にはZIPまたはAUMODが必要です"
        }
        val source = File(file.storedPath)
        require(source.isFile && source.length() == file.sizeBytes) {
            "元のMODパッケージが見つからないか、サイズが一致しません"
        }
        val expectedHash = file.sha256.lowercase()
        require(expectedHash.matches(Regex("[a-f0-9]{64}"))) {
            "MODパッケージのSHA-256情報が正しくありません"
        }
        val aumodInspection = if (isAumod) {
            AumodPackageInspector.inspect(source).also { inspection ->
                require(inspection.archiveSha256 == expectedHash) {
                    "解析後にAUMODが変更された可能性があります。もう一度解析してください"
                }
                require(
                    AumodRuntimeCompatibility.supportsDeviceAbis(
                        Build.SUPPORTED_ABIS.toList(),
                        inspection.manifest.abis
                    )
                ) {
                    "この端末はAUMOD v1のarm64-v8a実行要件に対応していません。ファイルは導入しませんでした。"
                }
                val manifest = inspection.manifest
                require(
                    metadata.detectedFormat == "AUMOD Android MOD package" &&
                        metadata.modId == manifest.modId &&
                        metadata.modName == manifest.name &&
                        metadata.version == manifest.version &&
                        metadata.gameVersion == manifest.gameVersion &&
                        metadata.loader == "BepInEx Fusion"
                ) {
                    "解析記録とAUMODマニフェストが一致しません。もう一度解析してください"
                }
            }
        } else {
            require(hashFile(source) == expectedHash) {
                "取り込み後にMODパッケージが変更された可能性があります。もう一度取り込んでください"
            }
            null
        }
        aumodInspection?.let { validateAumodBepInExEntrypoint(source, it) }
        deploymentPreflight(
            file,
            metadata,
            installedGameVersion,
            expectedHash,
            aumodInspection?.manifest?.files
                ?.filter { it.role == "entrypoint" || it.role == "managed-library" }
                ?.map { it.path }
                .orEmpty()
        )
    }

    /**
     * Installs a ZIP containing managed .NET plugins and their relative resource files.
     * All DLLs are validated before any file is copied. The package is deployed into its own
     * BepInEx/plugins subfolder, which BepInEx scans recursively.
     */
    suspend fun installManagedPackage(
        file: ImportedFile,
        analyzedMetadata: ModMetadata? = null
    ): String = withContext(Dispatchers.IO) {
        val isAumod = file.fileType.equals("AUMOD", ignoreCase = true)
        require(file.fileType.equals("ZIP", ignoreCase = true) || isAumod) {
            "FusionCoreへのパッケージ導入はZIPまたはAUMODに対応しています"
        }
        require(file.sizeBytes in 1L..MAX_PACKAGE_ARCHIVE_BYTES) {
            "MODパッケージのサイズが上限（512MB）を超えています"
        }
        val source = File(file.storedPath)
        require(source.isFile && source.length() == file.sizeBytes) {
            "元のMODパッケージが見つからないか、サイズが一致しません"
        }
        val expectedArchiveHash = file.sha256.lowercase()
        require(expectedArchiveHash.matches(Regex("[a-f0-9]{64}"))) {
            "元パッケージのSHA-256情報が正しくありません"
        }
        val aumodInspection = if (isAumod) {
            AumodPackageInspector.inspect(source).also { inspection ->
                require(inspection.archiveSha256 == expectedArchiveHash) {
                    "AUMODのSHA-256が取り込み時の記録と一致しません"
                }
                require(
                    AumodRuntimeCompatibility.supportsDeviceAbis(
                        Build.SUPPORTED_ABIS.toList(),
                        inspection.manifest.abis
                    )
                ) {
                    "この端末はAUMOD v1のarm64-v8a実行要件に対応していません。導入を停止しました。"
                }
            }
        } else {
            require(hashFile(source) == expectedArchiveHash) {
                "取り込み後にMODパッケージが変更された可能性があります。もう一度取り込んでください"
            }
            null
        }

        val currentGame = GameIntegration(context).checkInstalled()
        val packageMetadata = analyzedMetadata ?: ModAnalyzer(context).analyze(file)
        require(packageMetadata.fileId == file.id) {
            "パッケージと解析結果のIDが一致しません"
        }
        aumodInspection?.let { inspection ->
            val manifest = inspection.manifest
            require(
                packageMetadata.detectedFormat == "AUMOD Android MOD package" &&
                    packageMetadata.modId == manifest.modId &&
                    packageMetadata.modName == manifest.name &&
                    packageMetadata.version == manifest.version &&
                    packageMetadata.gameVersion == manifest.gameVersion &&
                    packageMetadata.loader == "BepInEx Fusion"
            ) {
                "AUMODの解析記録と、導入直前に再検証したマニフェストが一致しません"
            }
        }
        aumodInspection?.let { validateAumodBepInExEntrypoint(source, it) }
        val preflight = deploymentPreflight(
            file,
            packageMetadata,
            currentGame.versionName.takeIf { currentGame.installed },
            expectedArchiveHash,
            aumodInspection?.manifest?.files
                ?.filter { it.role == "entrypoint" || it.role == "managed-library" }
                ?.map { it.path }
                .orEmpty()
        )
        require(!preflight.blocksInstallation) {
            "導入前診断で停止しました：\n" + preflight.blockingSummary()
        }
        val workspace = File(context.cacheDir, "fusioncore-package-" + UUID.randomUUID())
        val prepared = FusionCorePackageArchive.prepare(source, workspace)
        try {
            require(hashFile(source) == expectedArchiveHash) {
                "パッケージの読み取り中に元ファイルが変更されました。もう一度取り込んでください"
            }
            val filesToInstall = if (aumodInspection != null) {
                val expectedPaths = aumodInspection.manifest.files
                    .map { it.path.lowercase(Locale.ROOT) }
                    .toSet()
                val aumodManifestPath = AumodPackageInspector.MANIFEST_NAME.lowercase(Locale.ROOT)
                val stagedPayloadPaths = prepared.files
                    .map { it.relativePath.lowercase(Locale.ROOT) }
                    .filterNot { it == aumodManifestPath }
                    .toSet()
                require(prepared.files.count {
                    it.relativePath.equals(AumodPackageInspector.MANIFEST_NAME, ignoreCase = true)
                } == 1) {
                    "AUMODのルートマニフェストが展開結果に正確に1件ありません"
                }
                val payloadFiles = prepared.files.filterNot {
                    it.relativePath.equals(AumodPackageInspector.MANIFEST_NAME, ignoreCase = true)
                }
                require(stagedPayloadPaths == expectedPaths) {
                    "AUMODのマニフェストと展開したpayloadのファイル一覧が一致しません"
                }
                val stagedByPath = payloadFiles.associateBy {
                    it.relativePath.lowercase(Locale.ROOT)
                }
                aumodInspection.manifest.files.forEach { declaration ->
                    val staged = stagedByPath[declaration.path.lowercase(Locale.ROOT)]
                        ?: error("AUMODの宣言ファイルがstage結果にありません：${declaration.path}")
                    require(staged.sha256.equals(declaration.sha256, ignoreCase = true)) {
                        "stage後のpayload SHA-256がmanifestと一致しません：${declaration.path}"
                    }
                }
                val expectedManagedPaths = aumodInspection.manifest.files
                    .filter { it.role == "entrypoint" || it.role == "managed-library" }
                    .map { it.path.lowercase(Locale.ROOT) }
                    .toSet()
                val stagedManagedPaths = payloadFiles
                    .filter { it.isManagedAssembly }
                    .map { it.relativePath.lowercase(Locale.ROOT) }
                    .toSet()
                require(stagedManagedPaths == expectedManagedPaths) {
                    "AUMODのmanaged-library宣言と実際のDLL一覧が一致しません"
                }
                payloadFiles
            } else {
                prepared.files
            }
            val root = resolveStorageRoot()
            val gameFolder = ensureDirectory(root, AMONG_US_PACKAGE)
            val bepinexFolder = ensureDirectory(gameFolder, "BepInEx")
            val pluginsFolder = ensureDirectory(bepinexFolder, "plugins")
            val packageName = createPackageFolderName(file.displayName, expectedArchiveHash)
            val legacyRoot = FusionCorePackageIdentity.legacyRootPath(file.displayName, expectedArchiveHash)
            val recordsBeforeInstall = readManagedInstallRecords()
            val legacyRecord = recordsBeforeInstall.firstOrNull {
                it.rootPath == legacyRoot && it.displayName == file.displayName
            }
            val legacyPackage = pluginsFolder.findFile(legacyRoot)
            val currentPackage = pluginsFolder.findFile(packageName)

            require(!(legacyPackage != null && currentPackage != null)) {
                "旧形式と新形式の導入フォルダーが両方あります。内容を自動統合せず、バックアップ後に確認してください。"
            }
            if (legacyPackage != null) {
                require(legacyPackage.isDirectory) {
                    "旧形式の導入先にフォルダー以外の同名項目があります：$legacyRoot"
                }
                require(legacyRecord != null) {
                    "旧形式の導入フォルダーはありますが、アプリの所有権記録がありません。手動ファイルを保護するため導入を停止しました。"
                }
                require(legacyPackageMatches(legacyPackage, legacyRoot, legacyRecord, filesToInstall)) {
                    "旧形式の導入フォルダーと今回のパッケージ内容が完全一致しません。上書き・統合せず停止しました。必要なファイルをバックアップして確認してください。"
                }
            } else {
                require(legacyRecord == null) {
                    "旧形式の所有権記録はありますが、対応するフォルダーが見つかりません。二重導入を避けるため停止しました。"
                }
            }

            val adoptedLegacyRoot = legacyPackage != null && legacyRecord != null
            val effectivePackageName = if (adoptedLegacyRoot) legacyRoot else packageName
            val existingPackage = if (adoptedLegacyRoot) legacyPackage else currentPackage
            require(existingPackage == null || existingPackage.isDirectory) {
                "同名の導入先ファイルがあります：$effectivePackageName"
            }

            val packageFolder = existingPackage
                ?: pluginsFolder.createDirectory(effectivePackageName)
                ?: error("FusionCoreのpluginsフォルダーにMOD用フォルダーを作成できません")
            val createdPackageFolder = existingPackage == null
            val createdFiles = mutableListOf<Pair<DocumentFile, String>>()
            val createdDirectories = mutableListOf<Pair<DocumentFile, String>>()
            var newlyInstalledFiles = 0
            try {
                filesToInstall.forEach { item ->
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
                if (createdFiles.isNotEmpty() || adoptedLegacyRoot) {
                    val preparedByPath = filesToInstall.associateBy { it.relativePath }
                    val managedFiles = if (createdFiles.isNotEmpty()) {
                        createdFiles.map { (_, relativePath) ->
                            val item = preparedByPath[relativePath]
                                ?: error("導入記録に対応するZIPファイルがありません：$relativePath")
                            FusionCoreManagedFile(
                                relativePath = "$effectivePackageName/$relativePath",
                                sha256 = item.sha256,
                                sizeBytes = item.sizeBytes
                            )
                        }
                    } else {
                        // The legacy registry already owns these verified files. Reuse its records
                        // and refresh only the MOD snapshot; never claim extra user-added files.
                        legacyRecord!!.files
                    }
                    persistManagedInstall(
                        rootPath = effectivePackageName,
                        displayName = file.displayName,
                        files = managedFiles,
                        modSnapshot = FusionCoreModSnapshot.fromMetadata(
                            packageMetadata,
                            aumodInspection?.manifest?.files
                                ?.filter { it.role == "entrypoint" || it.role == "managed-library" }
                                ?.map { it.path }
                                .orEmpty()
                        )
                    )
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

            if (newlyInstalledFiles == 0 && adoptedLegacyRoot) {
                "旧形式で導入済みのMODを検証し、既存フォルダーのまま管理対象として引き継ぎました（DLL ${prepared.managedDllCount}件）"
            } else if (newlyInstalledFiles == 0) {
                "このMOD ZIPはすでに導入済みです（DLL ${prepared.managedDllCount}件）"
            } else {
                "FusionCoreへMODパッケージを導入しました：DLL ${prepared.managedDllCount}件 / 新規ファイル ${newlyInstalledFiles}件"
            }
        } finally {
            workspace.deleteRecursively()
        }
    }


    /**
     * Lists BepInEx plugin DLLs and package directories. Uninstall is offered only for entries
     * whose ownership record exists and whose recorded file hashes still match.
     */
    suspend fun listInstalledPlugins(): List<FusionCoreInstalledPlugin> = withContext(Dispatchers.IO) {
        val storageRoot = resolveStorageRoot()
        val pluginRoot = findPluginsDirectory(storageRoot)
            ?: return@withContext emptyList()
        val treeUri = storageRoot.uri
        val rootScan = toScanDocument(pluginRoot)
        val topLevel = runCatching {
            listChildrenBounded(rootScan, treeUri, MAX_PLUGIN_TREE_SCAN_NODES - 1)
        }.getOrElse {
            return@withContext listOf(incompletePluginInventoryRow("MODフォルダーの一覧を取得できませんでした"))
        }

        val records = readManagedInstallRecords()
        val recordByRoot = records.take(MAX_PLUGIN_ROOTS).associateBy { it.rootPath }
        val discoveredRoots = linkedSetOf<String>()
        val summariesByRoot = linkedMapOf<String, PluginTreeSummary>()
        var remainingNodes = (MAX_PLUGIN_TREE_SCAN_NODES - 1 - topLevel.children.size).coerceAtLeast(0)
        var inventoryIncomplete = topLevel.truncated || records.size > MAX_PLUGIN_ROOTS

        for (child in topLevel.children) {
            val childName = child.name.orEmpty()
            if (childName.isBlank() || !FusionCoreInstallRegistry.isSafeRootPath(childName)) continue
            when {
                child.isFile && childName.endsWith(".dll", ignoreCase = true) -> {
                    discoveredRoots += childName
                    summariesByRoot[childName] = PluginTreeSummary(
                        fileCount = 1,
                        sizeBytes = child.sizeBytes.coerceAtLeast(0L),
                        containsDll = true,
                        truncated = false,
                        nodesVisited = 0
                    )
                }
                child.isDirectory -> {
                    if (remainingNodes <= 0) {
                        inventoryIncomplete = true
                        break
                    }
                    val summary = summarizePluginTree(child, treeUri, remainingNodes)
                    remainingNodes = (remainingNodes - summary.nodesVisited).coerceAtLeast(0)
                    summariesByRoot[childName] = summary
                    if (summary.truncated) inventoryIncomplete = true
                    if (summary.containsDll) discoveredRoots += childName
                }
            }
        }
        records.take(MAX_PLUGIN_ROOTS).forEach { discoveredRoots += it.rootPath }
        if (discoveredRoots.size > MAX_PLUGIN_ROOTS) inventoryIncomplete = true
        val rootsToDisplay = discoveredRoots.take(MAX_PLUGIN_ROOTS)
        var remainingHashChecks = MAX_PLUGIN_TREE_SCAN_NODES

        val result = rootsToDisplay.mapNotNull { rootPath ->
            if (!FusionCoreInstallRegistry.isSafeRootPath(rootPath)) return@mapNotNull null
            val document = pluginRoot.findFile(rootPath)
            val record = recordByRoot[rootPath]
            var summary = summariesByRoot[rootPath]
            if (summary == null && document != null) {
                if (remainingNodes <= 0) {
                    inventoryIncomplete = true
                } else {
                    summary = summarizePluginTree(toScanDocument(document), treeUri, remainingNodes)
                    remainingNodes = (remainingNodes - summary.nodesVisited).coerceAtLeast(0)
                    if (summary.truncated) inventoryIncomplete = true
                }
            }

            var contentChanged = false
            var missingTrackedFile = false
            var hashChecksTruncated = false
            if (record != null) {
                for (managedFile in record.files) {
                    if (remainingHashChecks <= 0) {
                        hashChecksTruncated = true
                        inventoryIncomplete = true
                        break
                    }
                    remainingHashChecks--
                    val target = findDocument(pluginRoot, managedFile.relativePath)
                    if (target == null) {
                        missingTrackedFile = true
                    } else if (!target.isFile || hashDocument(target.uri) != managedFile.sha256) {
                        contentChanged = true
                    }
                }
            }

            val displayName = record?.displayName ?: rootPath
            val baseStatus = when {
                record == null -> "外部導入MOD（このアプリから削除できません）"
                contentChanged -> "内容変更を検出（誤削除防止のため削除停止）"
                missingTrackedFile -> "管理対象ファイルの一部が見つかりません"
                hashChecksTruncated -> "管理対象ファイルのハッシュ確認が上限で省略されました"
                else -> "このアプリで導入・SHA-256検証済み"
            }
            val status = when {
                summary?.truncated == true -> "$baseStatus · 一覧集計は上限で省略"
                else -> baseStatus
            }
            FusionCoreInstalledPlugin(
                id = rootPath,
                displayName = displayName,
                relativePath = rootPath,
                isManagedByApp = record != null,
                canUninstall = record != null && !contentChanged && !missingTrackedFile && !hashChecksTruncated,
                fileCount = summary?.fileCount ?: (record?.files?.size ?: 0),
                sizeBytes = summary?.sizeBytes ?: (record?.files?.sumOf { it.sizeBytes } ?: 0L),
                status = status
            )
        }.sortedBy { it.displayName.lowercase() }

        if (inventoryIncomplete) {
            result + incompletePluginInventoryRow(
                "走査上限（${MAX_PLUGIN_TREE_SCAN_NODES}件）または保存記録上限に達しました。一部の外部MODは一覧・競合確認に含まれていない可能性があります。"
            )
        } else {
            result
        }
    }

    /**
     * Removes only paths the manager created. Every existing target is hash-checked before the
     * first deletion, so a user-modified file prevents the entire uninstall operation.
     */
    suspend fun uninstallManagedPlugin(rootPath: String): String = withContext(Dispatchers.IO) {
        synchronized(MANAGED_REGISTRY_LOCK) {
        require(FusionCoreInstallRegistry.isSafeRootPath(rootPath)) {
            "削除対象のMODパスが不正です"
        }
        val pluginRoot = findPluginsDirectory(resolveStorageRoot())
            ?: error("FusionCoreのpluginsフォルダーが見つかりません")
        var records = readManagedInstallRecords()
        val record = records.firstOrNull { it.rootPath == rootPath }
            ?: error("このアプリが導入したMODとして記録されていません。外部MODは削除しません")

        val targets = record.files.map { managedFile ->
            require(
                FusionCoreInstallRegistry.isSafeRelativePath(managedFile.relativePath) &&
                    (managedFile.relativePath == rootPath || managedFile.relativePath.startsWith("$rootPath/"))
            ) { "管理記録の保存先が不正です。安全のため削除を中止しました" }
            val document = findDocument(pluginRoot, managedFile.relativePath)
            if (document != null) {
                require(document.isFile) { "削除対象がファイルではありません：${managedFile.relativePath}" }
                require(hashDocument(document.uri) == managedFile.sha256) {
                    "内容が導入時から変更されています。誤削除防止のため削除を中止しました：${managedFile.relativePath}"
                }
            }
            managedFile to document
        }

        var removedFiles = 0
        targets.forEach { (managedFile, document) ->
            if (document != null) {
                val deleted = runCatching { document.delete() }.getOrDefault(false)
                require(deleted || !document.exists()) {
                    "MODファイルを削除できませんでした：${managedFile.relativePath}"
                }
                removedFiles++
            }
            val current = records.firstOrNull { it.rootPath == rootPath }
                ?: error("削除記録が見つかりません")
            val remainingFiles = current.files.filterNot { it.relativePath == managedFile.relativePath }
            records = if (remainingFiles.isEmpty()) {
                records.filterNot { it.rootPath == rootPath }
            } else {
                records.map { if (it.rootPath == rootPath) it.copy(files = remainingFiles) else it }
            }
            saveManagedInstallRecords(records)
        }

        record.files.forEach { cleanupEmptyParents(pluginRoot, it.relativePath) }
        val remainingRoot = pluginRoot.findFile(rootPath)
        val treeUri = resolveStorageRoot().uri
        val hasLeftovers = remainingRoot?.takeIf { it.isDirectory }?.let { directory ->
            val listing = runCatching {
                listChildrenBounded(toScanDocument(directory), treeUri, 0)
            }.getOrNull()
            listing == null || listing.truncated
        } ?: false
        val leftoverMessage = if (hasLeftovers) {
            "追加ファイルが残っているか一覧を確認できないためフォルダーは保持しました"
        } else {
            "空の導入フォルダーも整理しました"
        }
        "管理対象MODを削除しました：${removedFiles}件 / $leftoverMessage"
        }
    }

    private data class BoundedDocumentFiles(
        val documents: List<DocumentFile>,
        val truncated: Boolean
    )

    private fun listDocumentFilesBounded(
        folder: DocumentFile,
        treeUri: Uri,
        maxChildren: Int
    ): BoundedDocumentFiles {
        val listing = listChildrenBounded(toScanDocument(folder), treeUri, maxChildren)
        val documents = listing.children.mapNotNull { child ->
            val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, child.documentId)
            DocumentFile.fromSingleUri(context, uri)
        }
        return BoundedDocumentFiles(
            documents = documents,
            truncated = listing.truncated || documents.size != listing.children.size
        )
    }

    private data class PluginTreeSummary(
        val fileCount: Int,
        val sizeBytes: Long,
        val containsDll: Boolean,
        val truncated: Boolean,
        val nodesVisited: Int
    )

    private fun toScanDocument(document: DocumentFile): FusionCoreScanDocument =
        FusionCoreScanDocument(
            documentId = DocumentsContract.getDocumentId(document.uri),
            name = document.name,
            mimeType = document.type ?: if (document.isDirectory) {
                FusionCoreScanDocument.DIRECTORY_MIME_TYPE
            } else {
                null
            },
            sizeBytes = document.length().takeIf { it >= 0L } ?: -1L
        )

    private fun summarizePluginTree(
        root: FusionCoreScanDocument,
        treeUri: Uri,
        maxNodes: Int
    ): PluginTreeSummary {
        require(maxNodes >= 0)
        var visited = 0

        fun visit(node: FusionCoreScanDocument, depth: Int): PluginTreeSummary {
            if (depth > MAX_PLUGIN_TREE_SCAN_DEPTH || visited >= maxNodes) {
                return PluginTreeSummary(0, 0L, false, true, visited)
            }
            visited++
            val name = node.name.orEmpty()
            if (node.isFile) {
                return PluginTreeSummary(
                    fileCount = 1,
                    sizeBytes = node.sizeBytes.coerceAtLeast(0L),
                    containsDll = name.endsWith(".dll", ignoreCase = true),
                    truncated = false,
                    nodesVisited = visited
                )
            }
            if (!node.isDirectory) return PluginTreeSummary(0, 0L, false, false, visited)

            var fileCount = 0
            var sizeBytes = 0L
            var containsDll = false
            var truncated = false
            val remainingChildren = (maxNodes - visited).coerceAtLeast(0)
            val listing = runCatching {
                listChildrenBounded(node, treeUri, remainingChildren)
            }.getOrElse {
                return PluginTreeSummary(0, 0L, false, true, visited)
            }
            for ((index, child) in listing.children.withIndex()) {
                if (visited >= maxNodes) {
                    truncated = true
                    break
                }
                val childSummary = visit(child, depth + 1)
                fileCount += childSummary.fileCount
                sizeBytes = if (Long.MAX_VALUE - sizeBytes < childSummary.sizeBytes) {
                    Long.MAX_VALUE
                } else {
                    sizeBytes + childSummary.sizeBytes
                }
                containsDll = containsDll || childSummary.containsDll
                truncated = truncated || childSummary.truncated
                if (visited >= maxNodes && index < listing.children.lastIndex) {
                    truncated = true
                    break
                }
            }
            truncated = truncated || listing.truncated
            return PluginTreeSummary(fileCount, sizeBytes, containsDll, truncated, visited)
        }

        return visit(root, 0)
    }

    private fun incompletePluginInventoryRow(message: String) = FusionCoreInstalledPlugin(
        id = "__fusioncore_inventory_incomplete__",
        displayName = "MOD一覧の一部を未確認",
        relativePath = "",
        isManagedByApp = false,
        canUninstall = false,
        fileCount = 0,
        sizeBytes = 0L,
        status = message
    )

    private fun findPluginsDirectory(root: DocumentFile): DocumentFile? {
        val game = root.findFile(AMONG_US_PACKAGE)?.takeIf { it.isDirectory } ?: return null
        val bepinex = game.findFile("BepInEx")?.takeIf { it.isDirectory } ?: return null
        return bepinex.findFile("plugins")?.takeIf { it.isDirectory }
    }

    private data class CoexistenceContext(
        val issues: List<CompatibilityIssue>,
        val inspectedSnapshots: List<FusionCoreModSnapshot>,
        val uninspectedManagedModCount: Int,
        val untrackedExternalModCount: Int?
    )

    /**
     * AUMOD v1 targets the embedded BepInEx Fusion IL2CPP loader. A managed DLL alone
     * is not a Chainloader entrypoint; require a verified concrete BasePlugin class
     * carrying BepInPlugin metadata before allowing package deployment.
     */
    private fun validateAumodBepInExEntrypoint(
        source: File,
        inspection: AumodPackageInspection
    ) {
        val report = AumodBepInExEntrypointAnalyzer.inspectArchive(source, inspection)
        require(report.isVerified) {
            "AUMODのentrypointがBepInEx Fusion IL2CPPプラグインとして確認できません。導入を停止しました：${report.details}" +
                report.pluginTypes.takeIf { it.isNotEmpty() }?.joinToString("、", prefix = "\n候補クラス：").orEmpty()
        }
    }

    private fun deploymentPreflight(
        file: ImportedFile,
        metadata: ModMetadata,
        installedGameVersion: String?,
        expectedArchiveHash: String,
        declaredManagedDllNames: List<String> = emptyList()
    ): FusionCoreDeploymentPreflight {
        val candidateRoot = createPackageFolderName(file.displayName, expectedArchiveHash)
        val legacyRoot = FusionCorePackageIdentity.legacyRootPath(file.displayName, expectedArchiveHash)
        val records = readManagedInstallRecords()
        val matchingLegacyRecordExists = records.any {
            it.rootPath == legacyRoot && it.displayName == file.displayName
        }
        val coexistence = coexistenceFor(
            incoming = FusionCoreModSnapshot.fromMetadata(metadata, declaredManagedDllNames),
            skipRootPath = candidateRoot,
            additionalSkipRootPaths = if (matchingLegacyRecordExists) setOf(legacyRoot) else emptySet(),
            records = records,
            installedGameVersion = installedGameVersion
        )
        return FusionCoreDeploymentAnalyzer.assess(
            file = file,
            metadata = metadata,
            installedGameVersion = installedGameVersion,
            installedMods = coexistence.inspectedSnapshots,
            uninspectedManagedModCount = coexistence.uninspectedManagedModCount,
            untrackedExternalModCount = coexistence.untrackedExternalModCount
        )
    }

    private fun coexistenceFor(
        incoming: FusionCoreModSnapshot,
        skipRootPath: String?,
        additionalSkipRootPaths: Set<String> = emptySet(),
        records: List<FusionCoreManagedInstall> = readManagedInstallRecords(),
        installedGameVersion: String? = GameIntegration(context).checkInstalled().versionName
    ): CoexistenceContext {
        val existing = records.filterNot {
            it.rootPath == skipRootPath || it.rootPath in additionalSkipRootPaths
        }
        val snapshots = mutableListOf<FusionCoreModSnapshot>()
        var uninspected = 0
        existing.forEach { record ->
            val snapshot = record.modSnapshot
            if (snapshot == null || (snapshot.modId.isNullOrBlank() && snapshot.modName.isNullOrBlank())) {
                uninspected++
            } else {
                val recordedDllNames = record.files
                    .map { it.relativePath.substringAfterLast('/') }
                    .filter { it.endsWith(".dll", ignoreCase = true) }
                snapshots += snapshot.copy(
                    dllNames = (snapshot.dllNames + recordedDllNames)
                        .distinctBy { it.lowercase(Locale.ROOT) }
                        .take(100)
                )
            }
        }
        val externalCount = countUntrackedExternalPluginRoots(records)
        val report = FusionCoreCoexistenceAnalyzer.inspect(
            incoming = incoming,
            installed = snapshots,
            uninspectedManagedModCount = uninspected,
            untrackedExternalModCount = externalCount,
            installedGameVersion = installedGameVersion
        )
        return CoexistenceContext(
            issues = report.issues,
            inspectedSnapshots = snapshots,
            uninspectedManagedModCount = uninspected,
            untrackedExternalModCount = externalCount
        )
    }

    private fun countUntrackedExternalPluginRoots(
        records: List<FusionCoreManagedInstall>
    ): Int? {
        val storageRoot = try {
            resolveStorageRoot()
        } catch (_: Exception) {
            return null
        }
        val pluginRoot = findPluginsDirectory(storageRoot) ?: return 0
        val treeUri = storageRoot.uri
        val topLevel = runCatching {
            listChildrenBounded(
                toScanDocument(pluginRoot),
                treeUri,
                MAX_PLUGIN_TREE_SCAN_NODES - 1
            )
        }.getOrNull() ?: return null
        if (topLevel.truncated) return null

        val managedRoots = records.map { it.rootPath }.toSet()
        var remainingNodes = (MAX_PLUGIN_TREE_SCAN_NODES - 1 - topLevel.children.size).coerceAtLeast(0)
        var count = 0
        for (child in topLevel.children) {
            val name = child.name.orEmpty()
            val containsPlugin = when {
                child.isFile -> name.endsWith(".dll", ignoreCase = true)
                child.isDirectory -> {
                    if (remainingNodes <= 0) return null
                    val summary = summarizePluginTree(child, treeUri, remainingNodes)
                    remainingNodes = (remainingNodes - summary.nodesVisited).coerceAtLeast(0)
                    if (summary.truncated) return null
                    summary.containsDll
                }
                else -> false
            }
            if (containsPlugin && name !in managedRoots) count++
        }
        return count
    }

    /**
     * A legacy package is eligible for in-place adoption only when the old ownership record
     * exactly describes the staged archive payload and every recorded file still hashes
     * correctly on disk. Extra, unrecorded files are deliberately left untouched.
     */
    private fun legacyPackageMatches(
        packageFolder: DocumentFile,
        legacyRoot: String,
        record: FusionCoreManagedInstall,
        expectedFiles: List<PreparedFusionPluginFile>
    ): Boolean {
        if (!FusionCoreLegacyPackageAdoption.recordMatches(legacyRoot, record, expectedFiles)) {
            return false
        }
        // A valid ownership record is not enough: verify every recorded file still exists
        // at the expected destination with its staged SHA-256 before reusing the old root.
        for (expected in expectedFiles) {
            val document = findDocument(packageFolder, expected.relativePath) ?: return false
            if (!document.isFile) return false
            val actualHash = runCatching { hashDocument(document.uri) }.getOrNull() ?: return false
            if (!actualHash.equals(expected.sha256, ignoreCase = true)) return false
        }
        return true
    }

    private fun readManagedInstallRecords(): List<FusionCoreManagedInstall> {
        val raw = preferences.getString(KEY_MANAGED_INSTALLS, null)
        return FusionCoreInstallRegistry.decodeOrNull(raw)
            ?: error("MOD管理記録が破損しているか、未対応の形式です。既存データ保護のため導入・削除を停止しました。設定データを確認するまで再初期化しません")
    }

    private fun saveManagedInstallRecords(records: List<FusionCoreManagedInstall>) {
        val saved = preferences.edit()
            .putString(KEY_MANAGED_INSTALLS, FusionCoreInstallRegistry.encode(records))
            .commit()
        check(saved) { "MODの管理記録を保存できませんでした" }
    }

    private fun persistManagedInstall(
        rootPath: String,
        displayName: String,
        files: List<FusionCoreManagedFile>,
        modSnapshot: FusionCoreModSnapshot? = null
    ) {
        synchronized(MANAGED_REGISTRY_LOCK) {
            val raw = preferences.getString(KEY_MANAGED_INSTALLS, null)
            val existing = FusionCoreInstallRegistry.decodeOrNull(raw)
                ?: error("MOD管理記録が破損または未対応の形式です。既存記録を保護するため新しい記録の保存を中止しました。")
            val merged = FusionCoreInstallRegistry.merge(
                existing = existing,
                rootPath = rootPath,
                displayName = displayName,
                newFiles = files,
                installedAt = System.currentTimeMillis(),
                modSnapshot = modSnapshot
            )
            saveManagedInstallRecords(merged)
        }
    }

    private fun cleanupEmptyParents(pluginRoot: DocumentFile, relativePath: String) {
        val treeUri = resolveStorageRoot().uri
        val segments = relativePath.split('/')
        for (count in segments.size - 1 downTo 1) {
            val parentPath = segments.take(count).joinToString("/")
            val directory = findDocument(pluginRoot, parentPath) ?: continue
            if (!directory.isDirectory) continue
            val listing = runCatching {
                listChildrenBounded(toScanDocument(directory), treeUri, 0)
            }.getOrNull() ?: break
            if (!listing.truncated) {
                val deleted = runCatching { directory.delete() }.getOrDefault(false)
                if (!deleted && directory.exists()) break
            } else {
                break
            }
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
        // Display names are stored separately. The filesystem identity is the complete archive hash.
        return FusionCorePackageIdentity.rootPath(archiveHash)
    }

    /**
     * Reads only the final maxBytes of a SAF document. Large or repeatedly appended logs
     * cannot cause an unbounded allocation.
     */
    private fun readDocumentPrefix(
        document: FusionCoreScanDocument,
        treeUri: Uri,
        maxBytes: Int
    ): ByteArray {
        require(maxBytes > 0)
        val documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, document.documentId)
        val input = context.contentResolver.openInputStream(documentUri)
            ?: error("DLLファイルを開けません：" + (document.name ?: "unknown"))
        val output = ByteArrayOutputStream(minOf(maxBytes, 64 * 1024))
        input.use { source ->
            val buffer = ByteArray(8 * 1024)
            while (output.size() < maxBytes) {
                val count = source.read(buffer, 0, minOf(buffer.size, maxBytes - output.size()))
                if (count < 0) break
                if (count == 0) continue
                output.write(buffer, 0, count)
            }
        }
        return output.toByteArray()
    }

    private fun readDocumentTail(document: DocumentFile, maxBytes: Int): String {
        require(maxBytes > 0)
        val descriptor = context.contentResolver.openFileDescriptor(document.uri, "r")
            ?: error("ログファイルを開けません：" + (document.name ?: "unknown"))
        descriptor.use { pfd ->
            val declaredLength = document.length()
            val desiredOffset = if (declaredLength > maxBytes) declaredLength - maxBytes else 0L
            val seeked = try {
                android.system.Os.lseek(
                    pfd.fileDescriptor,
                    desiredOffset,
                    android.system.OsConstants.SEEK_SET
                )
                true
            } catch (_: android.system.ErrnoException) {
                false
            }

            val output = ByteArrayOutputStream(minOf(maxBytes, 64 * 1024))
            val buffer = ByteArray(8 * 1024)
            val source = FileInputStream(pfd.fileDescriptor)
            while (output.size() < maxBytes) {
                val count = source.read(buffer, 0, minOf(buffer.size, maxBytes - output.size()))
                if (count < 0) break
                if (count == 0) continue
                output.write(buffer, 0, count)
            }
            val text = output.toByteArray().toString(Charsets.UTF_8)
            val fullFileFitsLimit = declaredLength in 0L..maxBytes.toLong()
            return if (seeked && declaredLength >= 0L || fullFileFitsLimit) {
                text
            } else {
                "[ファイルサイズまたは末尾位置を確認できないため、先頭の最大 $maxBytes bytesを表示しています。]\n$text"
            }
        }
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

    /** Returns null when the component cannot be inspected, otherwise its manifest exported flag. */
    private fun exportedActivity(packageName: String, className: String): Boolean? = try {
        val component = ComponentName(packageName, className)
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getActivityInfo(
                component,
                PackageManager.ComponentInfoFlags.of(0)
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getActivityInfo(component, 0)
        }
        info.exported
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: SecurityException) {
        null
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

    internal data class FusionCoreScanDocument(
        val documentId: String,
        val name: String?,
        val mimeType: String?,
        val sizeBytes: Long
    ) {
        val isDirectory: Boolean
            get() = mimeType == DIRECTORY_MIME_TYPE

        val isFile: Boolean
            get() = !isDirectory

        companion object {
            const val DIRECTORY_MIME_TYPE = "vnd.android.document/directory"
        }
    }

    private data class BoundedChildDocuments(
        val children: List<FusionCoreScanDocument>,
        val truncated: Boolean
    )

    private fun listChildrenBounded(
        parent: FusionCoreScanDocument,
        treeUri: Uri,
        maxChildren: Int
    ): BoundedChildDocuments {
        require(maxChildren >= 0)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parent.documentId)
        val args = Bundle().apply {
            putInt(ContentResolver.QUERY_ARG_LIMIT, maxChildren + 1)
            putStringArray(
                ContentResolver.QUERY_ARG_SORT_COLUMNS,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            )
            putInt(
                ContentResolver.QUERY_ARG_SORT_DIRECTION,
                ContentResolver.QUERY_SORT_DIRECTION_ASCENDING
            )
        }
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE
        )
        val cursor = context.contentResolver.query(childrenUri, projection, args, null)
            ?: error("子フォルダー一覧を取得できません")
        cursor.use { result ->
            val idColumn = result.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameColumn = result.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeColumn = result.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val sizeColumn = result.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            val children = ArrayList<FusionCoreScanDocument>(minOf(maxChildren, 256))
            var rowsRead = 0
            var truncated = false
            while (result.moveToNext()) {
                rowsRead++
                if (rowsRead > maxChildren) {
                    truncated = true
                    break
                }
                val childId = result.getString(idColumn)
                val childName = if (nameColumn >= 0 && !result.isNull(nameColumn)) {
                    result.getString(nameColumn)
                } else null
                val mimeType = if (mimeColumn >= 0 && !result.isNull(mimeColumn)) {
                    result.getString(mimeColumn)
                } else null
                val sizeBytes = if (sizeColumn >= 0 && !result.isNull(sizeColumn)) {
                    result.getLong(sizeColumn).coerceAtLeast(0L)
                } else {
                    -1L
                }
                children += FusionCoreScanDocument(
                    documentId = childId,
                    name = childName,
                    mimeType = mimeType,
                    sizeBytes = sizeBytes
                )
            }
            return BoundedChildDocuments(children, truncated)
        }
    }

    private fun installedApplicationInfo(packageName: String): ApplicationInfo? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getApplicationInfo(
                packageName,
                PackageManager.ApplicationInfoFlags.of(0)
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getApplicationInfo(packageName, 0)
        }
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: SecurityException) {
        null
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
        private const val KEY_MANAGED_INSTALLS = "managed_installs_v1"
        private val MANAGED_REGISTRY_LOCK = Any()
        private const val MAX_PLUGIN_BYTES = 128L * 1024L * 1024L
        private const val MAX_PACKAGE_ARCHIVE_BYTES = 512L * 1024L * 1024L
        private const val MAX_RUNTIME_LOG_BYTES = 2 * 1024 * 1024
        private const val MAX_RUNTIME_EVENT_EXCERPT = 30
    private const val MAX_RUNTIME_LOG_CANDIDATES = 128
        private const val MAX_PLUGIN_TREE_SCAN_NODES = 8_000
        private const val MAX_PLUGIN_TREE_SCAN_DEPTH = 16
        private const val MAX_PLUGIN_ROOTS = 2_000
        private const val MAX_ASSEMBLY_SCAN_NODES = 8_000
        private const val MAX_ASSEMBLY_SCAN_FILES = 400
        private const val MAX_ASSEMBLY_SCAN_DEPTH = 16
        private const val MAX_ASSEMBLY_FILE_BYTES = 8 * 1024 * 1024
        private const val MAX_ASSEMBLY_SCAN_BYTES = 128L * 1024L * 1024L
        private const val MAX_CRASH_LOG_BYTES = 96 * 1024
    }
}
