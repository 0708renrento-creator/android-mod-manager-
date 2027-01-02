package jp.androidmodmanager.ui

import jp.androidmodmanager.BuildConfig
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import jp.androidmodmanager.data.FileRepository
import jp.androidmodmanager.data.GithubRepositoryManager
import jp.androidmodmanager.data.CompatibilityAnalyzer
import jp.androidmodmanager.data.CompatibilityIssue
import jp.androidmodmanager.data.CompatibilityState
import jp.androidmodmanager.data.ProfileCompatibilityReport
import jp.androidmodmanager.data.DependencyGraphStatus
import jp.androidmodmanager.data.GameInstallStatus
import jp.androidmodmanager.data.ModLauncherStatus
import jp.androidmodmanager.data.GameIntegration
import jp.androidmodmanager.data.FusionCoreIntegration
import jp.androidmodmanager.data.FusionCoreRuntimeHost
import jp.androidmodmanager.data.FusionCoreRuntimeLaunchResult
import jp.androidmodmanager.data.FusionCoreDeploymentAnalyzer
import jp.androidmodmanager.data.FusionCoreDeploymentPreflight
import jp.androidmodmanager.data.FusionCoreInstalledPlugin
import jp.androidmodmanager.data.FusionCoreStatus
import jp.androidmodmanager.data.FusionCoreLaunchPreflightLevel
import jp.androidmodmanager.data.FusionCoreLaunchPreflightReport
import jp.androidmodmanager.data.FusionCoreRuntimeReport
import jp.androidmodmanager.data.FusionCoreAssemblyCompatibilityReport
import jp.androidmodmanager.data.ImportedFile
import jp.androidmodmanager.data.ModMetadata
import jp.androidmodmanager.data.ModProfile
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale

private val appBackground = Color(0xFF0B1020)
private val panelColor = Color(0xFF151E32)
private val accent = Color(0xFF8AA4FF)
private val muted = Color(0xFF9BA8C1)

private enum class Page(val label: String) {
    HOME("ホーム"), FILES("ファイル"), MODS("MOD管理"), PROFILES("プロファイル"), GITHUB("GitHub"), SETTINGS("設定")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModManagerApp(repository: FileRepository, githubManager: GithubRepositoryManager) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val files by repository.observeFiles().collectAsState(initial = emptyList())
    val analyses by repository.observeMetadata().collectAsState(initial = emptyList())
    val profiles by repository.observeProfiles().collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var page by remember { mutableStateOf(Page.HOME) }
    var search by remember { mutableStateOf("") }
    var pendingDelete by remember { mutableStateOf<ImportedFile?>(null) }
    var pendingExport by remember { mutableStateOf<ImportedFile?>(null) }
    var pendingBackupProfile by remember { mutableStateOf<ModProfile?>(null) }
    var selectedProfileId by remember { mutableStateOf<String?>(null) }
    val effectiveProfileId = selectedProfileId
        ?: profiles.firstOrNull { it.isActive }?.id
        ?: profiles.firstOrNull()?.id
    val profileFileIdsFlow = remember(effectiveProfileId) {
        if (effectiveProfileId == null) flowOf(emptyList<String>())
        else repository.observeProfileFileIds(effectiveProfileId)
    }
    val profileFileIds by profileFileIdsFlow.collectAsState(initial = emptyList())
    var analyzingFileId by remember { mutableStateOf<String?>(null) }
    var gameStatus by remember { mutableStateOf(GameIntegration(context).checkInstalled()) }
    var starlightStatus by remember { mutableStateOf(GameIntegration(context).checkStarlightInstalled()) }
    var fusionCoreStatus by remember { mutableStateOf(FusionCoreIntegration(context).checkStatus()) }
    var fusionLaunchPreflight by remember { mutableStateOf<FusionCoreLaunchPreflightReport?>(null) }
    var fusionLaunchPreflightLoading by remember { mutableStateOf(false) }
    var pendingFusionInstall by remember { mutableStateOf<Pair<ImportedFile, ModMetadata>?>(null) }
    var pendingFusionPackage by remember { mutableStateOf<Triple<ImportedFile, FusionCoreDeploymentPreflight, ModMetadata>?>(null) }
    var pendingFusionUninstall by remember { mutableStateOf<FusionCoreInstalledPlugin?>(null) }
    var installedFusionPlugins by remember { mutableStateOf(emptyList<FusionCoreInstalledPlugin>()) }
    var fusionCorePluginsLoading by remember { mutableStateOf(false) }
    var fusionRuntimeReport by remember { mutableStateOf<FusionCoreRuntimeReport?>(null) }
    var fusionRuntimeLoading by remember { mutableStateOf(false) }
    var embeddedRuntimeLaunching by remember { mutableStateOf(false) }
    var fusionAssemblyReport by remember { mutableStateOf<FusionCoreAssemblyCompatibilityReport?>(null) }
    var fusionAssemblyLoading by remember { mutableStateOf(false) }

    val refreshFusionCoreAssemblies: () -> Unit = {
        if (!fusionCoreStatus.storageRootConfigured) {
            scope.launch { snackbar.showSnackbar("先にFusionCoreフォルダーを設定してください。") }
        } else {
            scope.launch {
                fusionAssemblyLoading = true
                try {
                    fusionAssemblyReport = FusionCoreIntegration(context).inspectAssemblyCompatibility()
                } catch (error: Exception) {
                    snackbar.showSnackbar("DLL依存関係の照合に失敗しました：" + (error.message ?: "不明なエラー"))
                } finally {
                    fusionAssemblyLoading = false
                }
            }
        }
    }

    val refreshFusionCoreRuntime: () -> Unit = {
        if (!fusionCoreStatus.storageRootConfigured) {
            scope.launch { snackbar.showSnackbar("先にFusionCoreフォルダーを設定してください。") }
        } else {
            scope.launch {
                fusionRuntimeLoading = true
                try {
                    fusionRuntimeReport = FusionCoreIntegration(context).inspectRuntimeStatus()
                } catch (error: Exception) {
                    snackbar.showSnackbar("実行ログを読み取れませんでした：" + (error.message ?: "不明なエラー"))
                } finally {
                    fusionRuntimeLoading = false
                }
            }
        }
    }

    val refreshFusionCoreLaunchPreflight: () -> Unit = {
        scope.launch {
            fusionLaunchPreflightLoading = true
            try {
                fusionLaunchPreflight = FusionCoreIntegration(context).inspectLaunchPreflight()
                snackbar.showSnackbar("FusionCoreの起動前チェックが完了しました。")
            } catch (error: Exception) {
                snackbar.showSnackbar("起動前チェックに失敗しました：" + (error.message ?: "不明なエラー"))
            } finally {
                fusionLaunchPreflightLoading = false
            }
        }
    }

    val refreshFusionCorePlugins: () -> Unit = {
        if (!fusionCoreStatus.storageRootConfigured) {
            installedFusionPlugins = emptyList()
            fusionCorePluginsLoading = false
        } else {
            scope.launch {
                fusionCorePluginsLoading = true
                try {
                    installedFusionPlugins = FusionCoreIntegration(context).listInstalledPlugins()
                } catch (error: Exception) {
                    snackbar.showSnackbar("FusionCoreのMOD一覧を取得できませんでした：" + (error.message ?: "不明なエラー"))
                } finally {
                    fusionCorePluginsLoading = false
                }
            }
        }
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val integration = GameIntegration(context)
                gameStatus = integration.checkInstalled()
                starlightStatus = integration.checkStarlightInstalled()
                fusionCoreStatus = FusionCoreIntegration(context).checkStatus()
                if (fusionCoreStatus.storageRootConfigured) {
                    scope.launch {
                        fusionCorePluginsLoading = true
                        try {
                            installedFusionPlugins = FusionCoreIntegration(context).listInstalledPlugins()
                        } catch (_: Exception) {
                            // The MOD management page exposes an explicit retry action.
                        } finally {
                            fusionCorePluginsLoading = false
                        }
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(page, fusionCoreStatus.storageRootConfigured) {
        if (page == Page.MODS && fusionCoreStatus.storageRootConfigured) {
            fusionCorePluginsLoading = true
            try {
                installedFusionPlugins = FusionCoreIntegration(context).listInstalledPlugins()
            } catch (error: Exception) {
                snackbar.showSnackbar("FusionCoreのMOD一覧を取得できませんでした：" + (error.message ?: "不明なエラー"))
            } finally {
                fusionCorePluginsLoading = false
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isNotEmpty()) scope.launch {
            var imported = 0
            var duplicates = 0
            var failed = 0
            val knownHashes = files.map { it.sha256 }.toMutableSet()
            uris.forEach { uri ->
                try {
                    val result = repository.importFromUri(uri)
                    if (knownHashes.add(result.sha256)) imported++ else duplicates++
                } catch (_: Exception) {
                    failed++
                }
            }
            val message = buildString {
                append("取り込み完了：" + imported + "件")
                if (duplicates > 0) append(" / 重複 " + duplicates + "件")
                if (failed > 0) append(" / 失敗 " + failed + "件")
            }
            snackbar.showSnackbar(message)
        }
    }

    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri: Uri? ->
        val selected = pendingExport
        pendingExport = null
        if (uri != null && selected != null) scope.launch {
            try {
                repository.exportToUri(selected.id, uri)
                snackbar.showSnackbar("書き出しました：" + selected.displayName)
            } catch (error: Exception) {
                snackbar.showSnackbar("書き出しに失敗しました：" + (error.message ?: "不明なエラー"))
            }
        }
    }

    val backupPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri: Uri? ->
        val selected = pendingBackupProfile
        pendingBackupProfile = null
        if (uri != null && selected != null) scope.launch {
            try {
                repository.backupProfileToUri(selected.id, uri)
                snackbar.showSnackbar("バックアップを作成しました：" + selected.name)
            } catch (error: Exception) {
                snackbar.showSnackbar("バックアップに失敗しました：" + (error.message ?: "不明なエラー"))
            }
        }
    }

    val restorePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            try {
                val result = repository.restoreProfileBackupFromUri(uri)
                selectedProfileId = result.profileId
                snackbar.showSnackbar(
                    "復元完了：新規 " + result.restoredFiles + "件 / 再利用 " + result.reusedFiles + "件"
                )
            } catch (error: Exception) {
                snackbar.showSnackbar("復元に失敗しました：" + (error.message ?: "不明なエラー"))
            }
        }
    }

    val fusionCoreFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            try {
                FusionCoreIntegration(context).saveStorageRoot(uri)
                fusionCoreStatus = FusionCoreIntegration(context).checkStatus()
                scope.launch { snackbar.showSnackbar("FusionCoreの保存先を設定しました。") }
            } catch (error: Exception) {
                scope.launch {
                    snackbar.showSnackbar("保存先を設定できませんでした：" + (error.message ?: "不明なエラー"))
                }
            }
        }
    }

    val launchPicker = { picker.launch(arrayOf("*/*")) }
    val chooseFusionCoreFolder = { fusionCoreFolderPicker.launch(null) }
    val launchFusionCore: () -> Unit = {
        val integration = FusionCoreIntegration(context)
        val opened = if (fusionCoreStatus.installed) integration.launch() else integration.openReleasesPage()
        if (!opened) {
            scope.launch { snackbar.showSnackbar("FusionCoreを開けませんでした。公式配布ページを確認してください。") }
        } else if (fusionCoreStatus.installed) {
            scope.launch { snackbar.showSnackbar("FusionCoreを開きました。Among Usを選択して起動してください。") }
        }
    }
    val launchEmbeddedRuntime: () -> Unit = {
        scope.launch {
            if (embeddedRuntimeLaunching) return@launch
            embeddedRuntimeLaunching = true
            try {
                val runtimeHost = FusionCoreRuntimeHost(context)
                when (runtimeHost.launchAmongUs()) {
                    FusionCoreRuntimeLaunchResult.STARTED ->
                        snackbar.showSnackbar("起動前チェックが完了し、Androidが内蔵Bootstrap Activityの起動要求を受理しました。BepInExとChainloaderの完了はログ診断で確認してください。")
                    FusionCoreRuntimeLaunchResult.ALREADY_LAUNCHING ->
                        snackbar.showSnackbar("起動処理が進行中です。二重起動を防ぐため、追加の起動要求を止めました。")
                    FusionCoreRuntimeLaunchResult.GAME_NOT_INSTALLED ->
                        snackbar.showSnackbar("Android版Among Usがインストールされていません。")
                    FusionCoreRuntimeLaunchResult.DEVICE_ABI_UNSUPPORTED ->
                        snackbar.showSnackbar("この端末は内蔵ランタイムが必要とするarm64-v8aに対応していません。")
                    FusionCoreRuntimeLaunchResult.GAME_ABI_NOT_SUPPORTED ->
                        snackbar.showSnackbar("Among Us APKにarm64-v8a版libil2cpp.soがありません。")
                    FusionCoreRuntimeLaunchResult.GAME_ABI_SCAN_UNKNOWN ->
                        snackbar.showSnackbar("Among Us APKのABIを完全に確認できないため、起動を保留しました。")
                    FusionCoreRuntimeLaunchResult.STORAGE_PERMISSION_REQUIRED -> {
                        snackbar.showSnackbar("内蔵ランタイムにはFusionCore共有フォルダーへのストレージアクセス許可が必要です。")
                        if (!runtimeHost.openStoragePermissionSettings()) {
                            snackbar.showSnackbar("ストレージ権限の設定画面を開けませんでした。Androidのアプリ設定から許可してください。")
                        }
                    }
                    FusionCoreRuntimeLaunchResult.STORAGE_NOT_MOUNTED ->
                        snackbar.showSnackbar("共有ストレージを利用できません。端末のストレージ状態を確認してください。")
                    FusionCoreRuntimeLaunchResult.STORAGE_NOT_WRITABLE ->
                        snackbar.showSnackbar("FusionCoreフォルダーへ書き込めません。ストレージ権限と保存先を確認してください。")
                    FusionCoreRuntimeLaunchResult.APP_STORAGE_NOT_WRITABLE ->
                        snackbar.showSnackbar("アプリ専用のランタイム保存領域へ書き込めません。空き容量とアプリの保存領域を確認してください。")
                    FusionCoreRuntimeLaunchResult.STORAGE_ASSET_SIZE_UNKNOWN ->
                        snackbar.showSnackbar("Among UsのAssets容量を確認できないため、安全のため起動を保留しました。")
                    FusionCoreRuntimeLaunchResult.RUNTIME_ARCHIVE_SIZE_UNKNOWN ->
                        snackbar.showSnackbar("内蔵BepInEx/.NETランタイムの展開容量を確認できないため、安全のため起動を保留しました。")
                    FusionCoreRuntimeLaunchResult.EXTERNAL_SPACE_INSUFFICIENT ->
                        snackbar.showSnackbar("共有ストレージの空き容量が足りません。不要なファイルを整理してから再試行してください。")
                    FusionCoreRuntimeLaunchResult.APP_SPACE_INSUFFICIENT ->
                        snackbar.showSnackbar("アプリ専用ストレージの空き容量が足りません。不要なアプリデータを整理してから再試行してください。")
                    FusionCoreRuntimeLaunchResult.STORAGE_PREFLIGHT_FAILED ->
                        snackbar.showSnackbar("保存先の事前確認中にエラーが発生しました。ファイルや設定を変更せず起動を停止しました。")
                    FusionCoreRuntimeLaunchResult.LAUNCH_FAILED ->
                        snackbar.showSnackbar("内蔵ランタイムを起動できませんでした。ログと必要な権限を確認してください。")
                }
            } finally {
                embeddedRuntimeLaunching = false
            }
        }
    }
    val launchGame = {
        if (!GameIntegration(context).launchInstalledGame()) {
            scope.launch { snackbar.showSnackbar("通常版Among Usを起動できませんでした。インストール状態を再確認してください。") }
        }
    }
    val launchStarlight: () -> Unit = {
        val integration = GameIntegration(context)
        if (starlightStatus.installed) {
            if (integration.launchStarlight()) {
                scope.launch {
                    snackbar.showSnackbar("Starlightを開きました。対応MODはStarlight内で選択してください。")
                }
            } else {
                scope.launch { snackbar.showSnackbar("Starlightを起動できませんでした。アプリの状態を確認してください。") }
            }
        } else if (!integration.openStarlightStorePage()) {
            scope.launch { snackbar.showSnackbar("Starlightの入手ページを開けませんでした。") }
        }
    }

    MaterialTheme(colorScheme = darkColorScheme(
        primary = accent,
        onPrimary = Color(0xFF10182C),
        secondary = Color(0xFF7DD6C1),
        background = appBackground,
        surface = panelColor,
        onBackground = Color(0xFFF2F5FF),
        onSurface = Color(0xFFF2F5FF),
        surfaceVariant = Color(0xFF202B43),
        onSurfaceVariant = muted
    )) {
        Scaffold(
            containerColor = appBackground,
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text("Among Us MOD Manager", fontWeight = FontWeight.Bold)
                            Text(page.label, style = MaterialTheme.typography.labelSmall, color = muted)
                        }
                    },
                    actions = {
                        IconButton(onClick = launchPicker) {
                            Icon(Icons.Default.UploadFile, contentDescription = "ファイルを追加")
                        }
                    }
                )
            },
            bottomBar = {
                NavigationBar(containerColor = panelColor) {
                    Page.values().forEach { item ->
                        val icon = when (item) {
                            Page.HOME -> Icons.Default.Home
                            Page.FILES -> Icons.Default.Folder
                            Page.MODS -> Icons.Default.Extension
                            Page.PROFILES -> Icons.Default.Inventory2
                            Page.GITHUB -> Icons.Default.CloudDownload
                            Page.SETTINGS -> Icons.Default.Settings
                        }
                        NavigationBarItem(
                            selected = page == item,
                            onClick = { page = item },
                            icon = { Icon(icon, contentDescription = item.label) },
                            label = { Text(item.label, maxLines = 1) }
                        )
                    }
                }
            },
            snackbarHost = { SnackbarHost(snackbar) },
            floatingActionButton = {
                if (page == Page.FILES || page == Page.HOME) {
                    FloatingActionButton(onClick = launchPicker) {
                        Icon(Icons.Default.UploadFile, contentDescription = "ファイルを追加")
                    }
                }
            }
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                when (page) {
                    Page.HOME -> HomePage(
                        files = files,
                        gameStatus = gameStatus,
                        starlightStatus = starlightStatus,
                        onOpenFiles = { page = Page.FILES },
                        onImport = launchPicker,
                        onRefreshGame = {
                            val integration = GameIntegration(context)
                            gameStatus = integration.checkInstalled()
                            starlightStatus = integration.checkStarlightInstalled()
                            fusionCoreStatus = FusionCoreIntegration(context).checkStatus()
                        },
                        onLaunchGame = launchGame,
                        onLaunchStarlight = launchStarlight,
                        onOpenSnrGuide = { GameIntegration(context).openSnrAndroidGuide() },
                        fusionCoreStatus = fusionCoreStatus,
                        embeddedRuntimeLaunching = embeddedRuntimeLaunching,
                        fusionLaunchPreflight = fusionLaunchPreflight,
                        fusionLaunchPreflightLoading = fusionLaunchPreflightLoading,
                        onCheckFusionCoreLaunch = refreshFusionCoreLaunchPreflight,
                        onLaunchFusionCore = launchFusionCore,
                        onLaunchEmbeddedRuntime = launchEmbeddedRuntime,
                        onChooseFusionCoreFolder = chooseFusionCoreFolder
                    )
                    Page.FILES -> FilesPage(
                        files = files,
                        search = search,
                        onSearch = { search = it },
                        onDelete = { pendingDelete = it },
                        onExport = { file ->
                            pendingExport = file
                            exportPicker.launch(file.displayName)
                        },
                        onExtract = { file ->
                            scope.launch {
                                try {
                                    val folder = repository.extractZip(file.id)
                                    snackbar.showSnackbar("ZIPを展開しました：" + folder.name)
                                } catch (error: Exception) {
                                    snackbar.showSnackbar("展開できませんでした：" + (error.message ?: "不明なエラー"))
                                }
                            }
                        },
                        onInstallToFusionCore = { file ->
                            scope.launch {
                                try {
                                    val metadata = repository.analyzeFile(file.id)
                                    if (metadata.managedAssembly == true) {
                                        pendingFusionInstall = file to metadata
                                    } else {
                                        snackbar.showSnackbar("管理対象.NET DLLと確認できませんでした。FusionCoreには導入しません。")
                                    }
                                } catch (error: Exception) {
                                    snackbar.showSnackbar("DLL解析に失敗しました：" + (error.message ?: "不明なエラー"))
                                }
                            }
                        },
                        onInstallPackageToFusionCore = { file ->
                            scope.launch {
                                try {
                                    val metadata = repository.analyzeFile(file.id)
                                    val freshGameStatus = GameIntegration(context).checkInstalled()
                                    gameStatus = freshGameStatus
                                    val report = FusionCoreIntegration(context).analyzeManagedPackage(
                                        file,
                                        metadata,
                                        freshGameStatus.versionName.takeIf { freshGameStatus.installed }
                                    )
                                    pendingFusionPackage = Triple(file, report, metadata)
                                } catch (error: Exception) {
                                    snackbar.showSnackbar("導入前解析に失敗しました：" + (error.message ?: "不明なエラー"))
                                }
                            }
                        }
                    )
                    Page.MODS -> ModManagementPage(
                        files = files,
                        analyses = analyses.associateBy { it.fileId },
                        profileName = profiles.firstOrNull { it.id == effectiveProfileId }?.name,
                        profileFileIds = profileFileIds.toSet(),
                        installedGameVersion = gameStatus.versionName.takeIf { gameStatus.installed },
                        analyzingFileId = analyzingFileId,
                        onAnalyze = { file ->
                            analyzingFileId = file.id
                            scope.launch {
                                try {
                                    repository.analyzeFile(file.id)
                                    snackbar.showSnackbar("解析が完了しました：" + file.displayName)
                                } catch (error: Exception) {
                                    snackbar.showSnackbar("解析できませんでした：" + (error.message ?: "不明なエラー"))
                                } finally {
                                    analyzingFileId = null
                                }
                            }
                        },
                        onAddDependencies = { fileIds ->
                            val profileId = effectiveProfileId
                            if (profileId == null) {
                                scope.launch { snackbar.showSnackbar("先にプロファイルを作成してください。") }
                            } else {
                                scope.launch {
                                    var added = 0
                                    var failed = 0
                                    fileIds.distinct().forEach { fileId ->
                                        if (runCatching { repository.addFileToProfile(profileId, fileId) }.isSuccess) {
                                            added++
                                        } else {
                                            failed++
                                        }
                                    }
                                    val message = buildString {
                                        append("依存MODをプロファイルに追加：")
                                        append(added)
                                        append("件")
                                        if (failed > 0) append(" / 追加できなかったファイル " + failed + "件")
                                    }
                                    snackbar.showSnackbar(message)
                                }
                            }
                        },
                        installedFusionPlugins = installedFusionPlugins,
                        fusionCoreStorageConfigured = fusionCoreStatus.storageRootConfigured,
                        fusionCorePluginsLoading = fusionCorePluginsLoading,
                        onRefreshFusionCorePlugins = refreshFusionCorePlugins,
                        onUninstallFusionPlugin = { pendingFusionUninstall = it },
                        fusionRuntimeReport = fusionRuntimeReport,
                        fusionRuntimeLoading = fusionRuntimeLoading,
                        onInspectFusionRuntime = refreshFusionCoreRuntime,
                        fusionAssemblyReport = fusionAssemblyReport,
                        fusionAssemblyLoading = fusionAssemblyLoading,
                        onInspectFusionAssemblies = refreshFusionCoreAssemblies
                    )
                    Page.PROFILES -> ProfilesPage(
                        profiles = profiles,
                        files = files,
                        selectedProfileId = effectiveProfileId,
                        profileFileIds = profileFileIds.toSet(),
                        onSelect = { selectedProfileId = it },
                        onCreate = { name ->
                            scope.launch {
                                try {
                                    val created = repository.createProfile(name)
                                    selectedProfileId = created.id
                                    snackbar.showSnackbar("プロファイルを作成しました")
                                } catch (error: Exception) {
                                    snackbar.showSnackbar("作成できませんでした：" + (error.message ?: "不明なエラー"))
                                }
                            }
                        },
                        onActivate = { id ->
                            scope.launch {
                                try {
                                    repository.activateProfile(id)
                                    selectedProfileId = id
                                    snackbar.showSnackbar("アプリ内の既定プロファイルを変更しました")
                                } catch (error: Exception) {
                                    snackbar.showSnackbar("変更できませんでした：" + (error.message ?: "不明なエラー"))
                                }
                            }
                        },
                        onDelete = { id ->
                            scope.launch {
                                try {
                                    repository.deleteProfile(id)
                                    if (selectedProfileId == id) selectedProfileId = null
                                    snackbar.showSnackbar("プロファイルを削除しました")
                                } catch (error: Exception) {
                                    snackbar.showSnackbar("削除できませんでした：" + (error.message ?: "不明なエラー"))
                                }
                            }
                        },
                        onToggleFile = { fileId, checked ->
                            val profileId = effectiveProfileId
                            if (profileId != null) scope.launch {
                                try {
                                    if (checked) repository.addFileToProfile(profileId, fileId)
                                    else repository.removeFileFromProfile(profileId, fileId)
                                } catch (error: Exception) {
                                    snackbar.showSnackbar("ファイル構成を更新できませんでした：" + (error.message ?: "不明なエラー"))
                                }
                            }
                        },
                        onBackup = {
                            val profile = profiles.firstOrNull { it.id == effectiveProfileId }
                            if (profile != null) {
                                pendingBackupProfile = profile
                                backupPicker.launch(profile.name + "_backup.zip")
                            }
                        },
                        onRestore = { restorePicker.launch(arrayOf("application/zip", "application/octet-stream")) }
                    )
                    Page.GITHUB -> GithubPage(manager = githubManager)
                    Page.SETTINGS -> SettingsPage(files.size)
                }
            }
        }

        pendingFusionPackage?.let { (targetFile, preflight, analyzedMetadata) ->
            val diagnosticText = buildString {
                append("対象ファイル：")
                append(targetFile.displayName)
                append("\nMOD：")
                append(preflight.modName ?: "不明")
                append("  /  バージョン：")
                append(preflight.modVersion ?: "不明")
                append("\n対象Among Us：")
                append(preflight.targetGameVersion ?: "不明")
                append("  /  ローダー：")
                append(preflight.loader ?: "不明")
                append("\n導入済みMODとの共存チェック：")
                append(preflight.inspectedManagedModCount)
                append("件確認")
                if (preflight.uninspectedManagedModCount > 0) {
                    append(" / 旧記録など未照合 ")
                    append(preflight.uninspectedManagedModCount)
                    append("件")
                }
                if (preflight.untrackedExternalModCount == null) {
                    append(" / 外部MODは確認不可")
                } else if (preflight.untrackedExternalModCount > 0) {
                    append(" / 手動導入・外部MOD ")
                    append(preflight.untrackedExternalModCount)
                    append("件")
                }
                append("\n診断結果：")
                append(
                    when (preflight.state) {
                        CompatibilityState.INCOMPATIBLE -> "導入不可"
                        CompatibilityState.UNKNOWN -> "未確定（確認が必要）"
                        CompatibilityState.COMPATIBLE -> "静的チェック上の問題なし"
                    }
                )
                preflight.issues.forEach { issue ->
                    append("\n\n")
                    append(
                        when (issue.level) {
                            jp.androidmodmanager.data.DiagnosticLevel.BLOCKING -> "【停止】"
                            jp.androidmodmanager.data.DiagnosticLevel.UNKNOWN -> "【未確認】"
                            jp.androidmodmanager.data.DiagnosticLevel.WARNING -> "【注意】"
                        }
                    )
                    append(issue.title)
                    append("\n")
                    append(issue.message)
                    if (!issue.evidence.isNullOrBlank()) {
                        append("\n根拠：")
                        append(issue.evidence)
                    }
                }
                append("\n\nAUMODの場合は、導入直前にもマニフェスト・全payloadのSHA-256・DLL一覧を再検証します。この診断は静的な事前確認であり、ゲーム内動作やFusionCore側の承認は保証しません。導入したDLLはゲーム起動時に実行されます。")
            }
            AlertDialog(
                onDismissRequest = { pendingFusionPackage = null },
                title = { Text("FusionCore導入前診断") },
                text = { Text(diagnosticText, modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) },
                confirmButton = {
                    Button(
                        onClick = {
                            pendingFusionPackage = null
                            scope.launch {
                                try {
                                    val result = FusionCoreIntegration(context).installManagedPackage(targetFile, analyzedMetadata)
                                    snackbar.showSnackbar(result)
                                    refreshFusionCorePlugins()
                                } catch (error: Exception) {
                                    snackbar.showSnackbar("パッケージ導入に失敗しました：" + (error.message ?: "不明なエラー"))
                                }
                            }
                        },
                        enabled = !preflight.blocksInstallation
                    ) { Text(if (preflight.blocksInstallation) "不一致のため導入不可" else "診断を確認して導入") }
                },
                dismissButton = {
                    OutlinedButton(onClick = { pendingFusionPackage = null }) { Text("閉じる") }
                }
            )
        }

        pendingFusionInstall?.let { (targetFile, targetMetadata) ->
            AlertDialog(
                onDismissRequest = { pendingFusionInstall = null },
                title = { Text("FusionCoreへMODを導入しますか？") },
                text = {
                    Text(
                        "「" + targetFile.displayName + "」をAmong Us Android用のFusionCore/BepInEx/pluginsへコピーします。DLLはゲーム起動時にコードとして実行されます。信頼できる作者から入手したAndroid対応MODだけを導入してください。.NET DLLと判定できても、FusionCoreの.NET 10/BepInEx Fusionや現在のゲーム版との互換性は保証されません。"
                    )
                },
                confirmButton = {
                    Button(onClick = {
                        pendingFusionInstall = null
                        scope.launch {
                            try {
                                val result = FusionCoreIntegration(context)
                                    .installManagedPlugin(targetFile, targetMetadata)
                                snackbar.showSnackbar(result)
                                refreshFusionCorePlugins()
                            } catch (error: Exception) {
                                snackbar.showSnackbar("FusionCoreへの導入に失敗しました：" + (error.message ?: "不明なエラー"))
                            }
                        }
                    }) { Text("導入する") }
                },
                dismissButton = {
                    OutlinedButton(onClick = { pendingFusionInstall = null }) { Text("キャンセル") }
                }
            )
        }

        pendingFusionUninstall?.let { target ->
            AlertDialog(
                onDismissRequest = { pendingFusionUninstall = null },
                title = { Text("導入MODを削除しますか？") },
                text = {
                    Text(
                        "「${target.displayName}」のうち、このアプリが導入し、SHA-256が導入時と一致するファイルだけを削除します。手動で追加されたファイルや内容が変更されたファイルは削除しません。削除後にAmong Usを再起動してください。"
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            pendingFusionUninstall = null
                            scope.launch {
                                try {
                                    val result = FusionCoreIntegration(context).uninstallManagedPlugin(target.id)
                                    snackbar.showSnackbar(result)
                                    refreshFusionCorePlugins()
                                } catch (error: Exception) {
                                    snackbar.showSnackbar("MOD削除を中止しました：" + (error.message ?: "不明なエラー"))
                                    refreshFusionCorePlugins()
                                }
                            }
                        },
                        enabled = target.canUninstall
                    ) { Text("検証して削除") }
                },
                dismissButton = {
                    OutlinedButton(onClick = { pendingFusionUninstall = null }) { Text("キャンセル") }
                }
            )
        }

        pendingDelete?.let { target ->
            AlertDialog(
                onDismissRequest = { pendingDelete = null },
                title = { Text("ファイルを削除しますか？") },
                text = { Text("「" + target.displayName + "」と、このアプリで展開したフォルダーを削除します。") },
                confirmButton = {
                    Button(onClick = {
                        pendingDelete = null
                        scope.launch {
                            try {
                                repository.deleteFile(target.id)
                                snackbar.showSnackbar("ファイルを削除しました")
                            } catch (error: Exception) {
                                snackbar.showSnackbar("削除に失敗しました：" + (error.message ?: "不明なエラー"))
                            }
                        }
                    }) { Text("削除") }
                },
                dismissButton = {
                    OutlinedButton(onClick = { pendingDelete = null }) { Text("キャンセル") }
                }
            )
        }
    }
}

@Composable
private fun HomePage(
    files: List<ImportedFile>,
    gameStatus: GameInstallStatus,
    embeddedRuntimeLaunching: Boolean,
    starlightStatus: ModLauncherStatus,
    fusionCoreStatus: FusionCoreStatus,
    fusionLaunchPreflight: FusionCoreLaunchPreflightReport?,
    fusionLaunchPreflightLoading: Boolean,
    onCheckFusionCoreLaunch: () -> Unit,
    onLaunchFusionCore: () -> Unit,
    onLaunchEmbeddedRuntime: () -> Unit,
    onChooseFusionCoreFolder: () -> Unit,
    onOpenFiles: () -> Unit,
    onImport: () -> Unit,
    onRefreshGame: () -> Unit,
    onLaunchGame: () -> Unit,
    onLaunchStarlight: () -> Unit,
    onOpenSnrGuide: () -> Unit
) {
    val totalBytes = files.sumOf { it.sizeBytes }
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Spacer(Modifier.height(4.dp))
            Card(colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(24.dp)) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("MODファイルを、スマホで整理。", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text("ファイルの取り込み、整理、静的情報の解析、バックアップ用の書き出しができます。", color = muted)
                    Button(onClick = onImport, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.UploadFile, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("ファイルを取り込む")
                    }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MetricCard("登録ファイル", files.size.toString() + "件", Modifier.weight(1f))
                MetricCard("使用容量", formatBytes(totalBytes), Modifier.weight(1f))
            }
        }
        item { GameStatusCard(gameStatus, onRefreshGame, onLaunchGame) }
        item { StarlightStatusCard(starlightStatus, onLaunchStarlight, onOpenSnrGuide) }
        item {
            FusionCoreStatusCard(
                status = fusionCoreStatus,
                preflight = fusionLaunchPreflight,
                preflightLoading = fusionLaunchPreflightLoading,
                onLaunch = onLaunchFusionCore,
                onLaunchEmbeddedRuntime = onLaunchEmbeddedRuntime,
                embeddedRuntimeLaunching = embeddedRuntimeLaunching,
                onChooseFolder = onChooseFusionCoreFolder,
                onCheckLaunch = onCheckFusionCoreLaunch
            )
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = Color(0xFF7DD6C1))
                        Spacer(Modifier.width(8.dp))
                        Text("実装済み機能 · Phase 1〜38", fontWeight = FontWeight.Bold)
                    }
                    FeatureLine("ファイル選択・複数取り込み・書き出し")
                    FeatureLine("SHA-256による重複チェック")
                    FeatureLine("ZIPの安全な展開")
                    FeatureLine("APK / DLL / JSON / XMLの分類と解析")
                    FeatureLine("ファイル一覧・検索・削除")
                    FeatureLine("Among Us・Starlight・FusionCoreのインストール検出と起動")
                    FeatureLine("FusionCoreの保存先選択・DLL / ZIP / AUMOD導入・SHA-256検証")
                    FeatureLine("MODファイルのプラットフォーム注意表示")
                    FeatureLine("依存MOD・ローダー・ゲーム版の静的診断")
                    FeatureLine("端末内の不足依存・連鎖依存を検出")
                    FeatureLine("GitHubのRelease確認・SHA-256検証")
                    FeatureLine("条件付きのRelease ZIP自動保存")
                    FeatureLine("プロファイル内・導入済みMOD間の競合・重複検出")
                    FeatureLine("複数MODの同時導入・共存チェック")
                    FeatureLine("FusionCoreの起動ログ・プラグイン読み込み診断")
                    FeatureLine("Bootstrap・Native Library・Game Activityの起動イベント時系列")
                    FeatureLine("実行診断ログのワンタップコピー・失敗後のランタイム再初期化")
                    FeatureLine("AUMODのBepInEx属性・BasePlugin継承・コンストラクター検証")
                    FeatureLine("FusionCore由来のARM64 Native / CoreCLR資産をアプリ内にビルド統合")
                    FeatureLine("内蔵ランタイム起動ゲート・ストレージ権限チェック")
                    FeatureLine("DLL内部の.NETターゲット・BepInEx参照文字列の静的検出")
                    FeatureLine("SNRのStarlight公式経路とFusionCore直接起動の未検証表示")
                    FeatureLine("Roomデータベースの段階的な移行（既存データ保持）")
                }
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF302B20)), shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("MODを実際に起動するための注意", fontWeight = FontWeight.Bold, color = Color(0xFFFFD58A))
                    Text("アプリ内プロファイルは整理用です。Starlightでは公開カタログの対応MODを選択して起動します。独自Android MODは、FusionCore対応のmanaged DLLまたはDLLとアセットを含むZIPに限り、保存先を指定してBepInEx/pluginsへコピーできます。DLLの導入はゲーム内でコードを実行するため、信頼できる作者のMODだけを使用してください。", color = Color(0xFFE6D8BC), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item {
            OutlinedButton(onClick = onOpenFiles, modifier = Modifier.fillMaxWidth()) { Text("ファイル一覧を開く") }
            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
private fun GameStatusCard(status: GameInstallStatus, onRefresh: () -> Unit, onLaunch: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Among Us 接続状態", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(if (status.installed) "Android版を検出しました" else "Android版が見つかりません", color = if (status.installed) Color(0xFF7DD6C1) else muted)
                }
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Default.Refresh, contentDescription = "再確認", tint = accent)
                }
            }
            if (status.installed) {
                Text("パッケージ：" + GameIntegration.GAME_PACKAGE, color = muted, style = MaterialTheme.typography.bodySmall)
                Text("バージョン：" + (status.versionName ?: "不明") + " (" + (status.versionCode ?: 0) + ")", style = MaterialTheme.typography.bodyMedium)
                Button(onClick = onLaunch, modifier = Modifier.fillMaxWidth()) {
                    Text("通常版Among Usを起動")
                }
            } else {
                Text("ゲームをインストールしたあと、右上の再確認ボタンを押してください。", color = muted, style = MaterialTheme.typography.bodySmall)
            }
            Text("このボタンは通常版を起動します。アプリ内プロファイルのMODは適用されません。", color = Color(0xFFFFD58A), style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun StarlightStatusCard(
    status: ModLauncherStatus,
    onLaunch: () -> Unit,
    onOpenSnrGuide: () -> Unit
) {
    Card(colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Starlight連携", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        if (status.installed) "Android用MODランチャーを検出しました"
                        else "Starlightは未インストールです",
                        color = if (status.installed) Color(0xFF7DD6C1) else muted
                    )
                }
                Icon(Icons.Default.Extension, contentDescription = null, tint = accent)
            }
            if (status.installed) {
                Text(
                    "インストール済みバージョン：" + (status.versionName ?: "不明"),
                    color = muted,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Button(onClick = onLaunch, modifier = Modifier.fillMaxWidth()) {
                Text(if (status.installed) "Starlightを開く" else "Starlightの入手ページを開く")
            }
            OutlinedButton(onClick = onOpenSnrGuide, modifier = Modifier.fillMaxWidth()) {
                Text("SNRをStarlightで導入する手順")
            }
            Text(
                "SNRにはAndroid専用コード・アセットがあります。PC用DLLを読み込ませるのではなく、公式のAndroid対応版をStarlightから選択してください。",
                color = muted,
                style = MaterialTheme.typography.labelSmall
            )
        }
    }
}

@Composable
private fun FusionCoreStatusCard(
    status: FusionCoreStatus,
    preflight: FusionCoreLaunchPreflightReport?,
    preflightLoading: Boolean,
    onLaunch: () -> Unit,
    onLaunchEmbeddedRuntime: () -> Unit,
    embeddedRuntimeLaunching: Boolean,
    onChooseFolder: () -> Unit,
    onCheckLaunch: () -> Unit
) {
    val reportColor = when (preflight?.level) {
        FusionCoreLaunchPreflightLevel.READY -> Color(0xFF7DD6C1)
        FusionCoreLaunchPreflightLevel.CAUTION,
        FusionCoreLaunchPreflightLevel.UNKNOWN -> Color(0xFFFFD58A)
        FusionCoreLaunchPreflightLevel.BLOCKED -> Color(0xFFFF8A80)
        null -> muted
    }
    Card(colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("FusionCore連携 · Starlightなしの起動経路", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        if (status.installed) "FusionCoreランチャーを検出しました" else "FusionCoreは未インストールです",
                        color = if (status.installed) Color(0xFF7DD6C1) else muted
                    )
                }
                Icon(Icons.Default.Extension, contentDescription = null, tint = accent)
            }
            if (status.installed) {
                Text("インストール済みバージョン：" + (status.versionName ?: "不明"), color = muted, style = MaterialTheme.typography.bodySmall)
            }
            Text(
                if (status.storageRootConfigured) "保存先：FusionCoreフォルダーを設定済み" else "保存先：未設定",
                color = if (status.storageRootConfigured) Color(0xFF7DD6C1) else Color(0xFFFFD58A),
                style = MaterialTheme.typography.bodySmall
            )
            Button(
                onClick = onLaunchEmbeddedRuntime,
                enabled = !embeddedRuntimeLaunching,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (embeddedRuntimeLaunching) "内蔵ランタイム起動中…" else "内蔵ランタイムでAmong Usを起動")
            }
            OutlinedButton(onClick = onLaunch, modifier = Modifier.fillMaxWidth()) {
                Text(if (status.installed) "外部FusionCoreのゲーム選択画面を開く" else "外部FusionCore公式配布ページ")
            }
            OutlinedButton(onClick = onCheckLaunch, enabled = !preflightLoading, modifier = Modifier.fillMaxWidth()) {
                Text(if (preflightLoading) "起動条件を確認中..." else "外部FusionCoreの起動条件をチェック")
            }
            OutlinedButton(onClick = onChooseFolder, modifier = Modifier.fillMaxWidth()) {
                Text("FusionCoreフォルダーを指定")
            }
            preflight?.let { report ->
                HorizontalDivider(color = Color(0xFF2B3852))
                Text(report.headline, color = reportColor, fontWeight = FontWeight.Bold)
                Text(report.details, color = muted, style = MaterialTheme.typography.bodySmall)
                Text(
                    if (report.isGameLaunchCandidate) "判定：FusionCore経由の起動候補（実機ロード未確認）"
                    else "判定：起動条件の不足または未確認項目あり",
                    color = reportColor,
                    style = MaterialTheme.typography.labelSmall
                )
                report.blockers.forEach { Text("停止・未確認：" + it, color = Color(0xFFFF8A80), style = MaterialTheme.typography.labelSmall) }
                report.warnings.forEach { Text("注意：" + it, color = Color(0xFFFFD58A), style = MaterialTheme.typography.labelSmall) }
            }
            Text(
                "内蔵経路は固定リビジョンのFusionCore由来ランタイムを分離プロセスで起動します。初回はAndroidの全ファイルアクセス許可が必要です。診断ログを確認するには、下の「FusionCoreフォルダーを指定」で内部ストレージ直下のFusionCoreフォルダーを選んでください。",
                color = muted,
                style = MaterialTheme.typography.labelSmall
            )
            Text(
                "実機確認の順番：①内蔵ランタイムでAmong Usを起動 ②ゲームからアプリへ戻る ③「MOD管理」ページの「FusionCore 実行ログ診断」で「ログを確認」 ④「診断をコピー」で結果を保存。Chainloader完了後も、目的のMOD機能はゲーム内で別途確認します。",
                color = Color(0xFFFFD58A),
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun MetricCard(label: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier = modifier, colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(label, color = muted, style = MaterialTheme.typography.labelMedium)
            Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun FeatureLine(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = Color(0xFF7DD6C1), modifier = Modifier.size(17.dp))
        Spacer(Modifier.width(9.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun FilesPage(
    files: List<ImportedFile>,
    search: String,
    onSearch: (String) -> Unit,
    onDelete: (ImportedFile) -> Unit,
    onExport: (ImportedFile) -> Unit,
    onExtract: (ImportedFile) -> Unit,
    onInstallToFusionCore: (ImportedFile) -> Unit,
    onInstallPackageToFusionCore: (ImportedFile) -> Unit
) {
    val filtered = files.filter {
        it.displayName.contains(search, ignoreCase = true) || it.fileType.contains(search, ignoreCase = true)
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        OutlinedTextField(
            value = search,
            onValueChange = onSearch,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp),
            singleLine = true,
            label = { Text("ファイル名・種類で検索") }
        )
        if (filtered.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.Folder, contentDescription = null, tint = muted, modifier = Modifier.size(44.dp))
                    Text(if (files.isEmpty()) "ファイルはまだありません" else "一致するファイルがありません", fontWeight = FontWeight.Bold)
                    Text("右上または右下のボタンから取り込めます。", color = muted, style = MaterialTheme.typography.bodySmall)
                }
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(filtered, key = { it.id }) { file ->
                    FileCard(
                        file,
                        { onDelete(file) },
                        { onExport(file) },
                        { onExtract(file) },
                        { onInstallToFusionCore(file) },
                        { onInstallPackageToFusionCore(file) }
                    )
                }
                item { Spacer(Modifier.height(12.dp)) }
            }
        }
    }
}

@Composable
private fun FileCard(
    file: ImportedFile,
    onDelete: () -> Unit,
    onExport: () -> Unit,
    onExtract: () -> Unit,
    onInstallToFusionCore: () -> Unit,
    onInstallPackageToFusionCore: () -> Unit
) {
    Card(colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF273653)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(file.fileType.take(4), color = accent, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(file.displayName, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(file.fileType + " · " + formatBytes(file.sizeBytes), color = muted, style = MaterialTheme.typography.bodySmall)
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.DeleteOutline, contentDescription = "削除", tint = muted)
                }
            }
            Text("SHA-256  " + file.sha256.take(20) + "…", color = muted, style = MaterialTheme.typography.labelSmall)
            val dateText = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Locale.JAPAN).format(Date(file.importedAt))
            Text("取り込み：" + dateText, color = muted, style = MaterialTheme.typography.labelSmall)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onExport) {
                    Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("書き出す")
                }
                if (file.fileType == "ZIP") {
                    if (file.extractedPath != null) {
                        Text("展開済み", color = Color(0xFF7DD6C1), style = MaterialTheme.typography.labelMedium)
                    } else {
                        OutlinedButton(onClick = onExtract) {
                            Icon(Icons.Default.Archive, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("ZIPを展開")
                        }
                    }
                }
            }
            if (file.fileType == "DLL") {
                OutlinedButton(onClick = onInstallToFusionCore, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Extension, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("FusionCoreへ導入")
                }
            }
            if (file.fileType == "ZIP" || file.fileType == "AUMOD") {
                OutlinedButton(onClick = onInstallPackageToFusionCore, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Extension, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (file.fileType == "AUMOD") "AUMODをFusionCoreへ導入" else "ZIPをFusionCoreへ導入")
                }
            }
        }
    }
}

@Composable
private fun ModManagementPage(
    files: List<ImportedFile>,
    analyses: Map<String, ModMetadata>,
    profileName: String?,
    profileFileIds: Set<String>,
    installedGameVersion: String?,
    analyzingFileId: String?,
    onAnalyze: (ImportedFile) -> Unit,
    onAddDependencies: (List<String>) -> Unit,
    installedFusionPlugins: List<FusionCoreInstalledPlugin>,
    fusionCoreStorageConfigured: Boolean,
    fusionCorePluginsLoading: Boolean,
    onRefreshFusionCorePlugins: () -> Unit,
    onUninstallFusionPlugin: (FusionCoreInstalledPlugin) -> Unit,
    fusionRuntimeReport: FusionCoreRuntimeReport?,
    fusionRuntimeLoading: Boolean,
    onInspectFusionRuntime: () -> Unit,
    fusionAssemblyReport: FusionCoreAssemblyCompatibilityReport?,
    fusionAssemblyLoading: Boolean,
    onInspectFusionAssemblies: () -> Unit
) {
    val candidates = files.filter { it.fileType in setOf("DLL", "ZIP", "AUMOD", "APK", "JSON", "XML", "ARCHIVE") }
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("MODファイル解析", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("DLLのPE形式・CPU種別・.NET情報に加え、ZIP内のPC用ローダー構成、Windows専用部品、Android用ネイティブライブラリ、C#ソースの有無も確認します。", color = muted)
                    Text("解析は情報の読み取りだけです。ファイルの実行・インストール・ゲームへの注入は行いません。", color = Color(0xFFFFD58A), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        val diagnosticReport = CompatibilityAnalyzer.assessProfile(
            files = files,
            analyses = analyses.values.toList(),
            selectedFileIds = profileFileIds,
            installedGameVersion = installedGameVersion
        )
        item { CompatibilitySummaryCard(profileName, diagnosticReport, onAddDependencies) }
        item {
            FusionCoreInstalledModsCard(
                plugins = installedFusionPlugins,
                storageConfigured = fusionCoreStorageConfigured,
                loading = fusionCorePluginsLoading,
                onRefresh = onRefreshFusionCorePlugins,
                onUninstall = onUninstallFusionPlugin
            )
        }
        item {
            FusionCoreRuntimeReportCard(
                report = fusionRuntimeReport,
                loading = fusionRuntimeLoading,
                storageConfigured = fusionCoreStorageConfigured,
                onInspect = onInspectFusionRuntime
            )
        }
        item {
            FusionCoreAssemblyCompatibilityCard(
                report = fusionAssemblyReport,
                loading = fusionAssemblyLoading,
                storageConfigured = fusionCoreStorageConfigured,
                onInspect = onInspectFusionAssemblies
            )
        }
        if (candidates.isEmpty()) {
            item {
                Box(Modifier.fillMaxWidth().padding(vertical = 40.dp), contentAlignment = Alignment.Center) {
                    Text("解析できるファイルがありません。まずファイルを取り込んでください。", color = muted)
                }
            }
        }
        items(candidates, key = { it.id }) { file ->
            val metadata = analyses[file.id]
            Card(colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(file.displayName, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(file.fileType + " · " + formatBytes(file.sizeBytes), color = muted, style = MaterialTheme.typography.bodySmall)
                        }
                        OutlinedButton(onClick = { onAnalyze(file) }, enabled = analyzingFileId == null) {
                            Text(if (analyzingFileId == file.id) "解析中…" else if (metadata == null) "解析" else "再解析")
                        }
                    }
                    Text(platformNotice(file.fileType), color = Color(0xFFFFD58A), style = MaterialTheme.typography.bodySmall)
                    if (metadata != null) {
                        HorizontalDivider(color = Color(0xFF2B3852))
                        Text(metadata.modName ?: metadata.detectedFormat, fontWeight = FontWeight.Bold, color = accent)
                        MetadataLine("形式", metadata.detectedFormat)
                        MetadataLine("バージョン", metadata.version ?: "不明")
                        MetadataLine("作成者", metadata.author ?: "不明")
                        MetadataLine("対象ゲーム", metadata.gameVersion ?: "不明・互換性未確認")
                        MetadataLine("ローダー", metadata.loader ?: "不明")
                        metadata.architecture?.let { MetadataLine("CPU形式", it) }
                        metadata.managedAssembly?.let { MetadataLine(".NET DLL", if (it) "検出" else "未検出") }
                        metadata.manifestPath?.let { MetadataLine("情報元", it) }
                        if (metadata.detectedComponents.isNotBlank()) {
                            Text("検出した内容", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge)
                            metadata.detectedComponents.lines().take(22).forEach { line ->
                                Text("• " + line, color = muted, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        if (metadata.warnings.isNotBlank()) {
                            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF302B20)), shape = RoundedCornerShape(12.dp)) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("確認事項", color = Color(0xFFFFD58A), fontWeight = FontWeight.SemiBold)
                                    metadata.warnings.lines().take(5).forEach { warning ->
                                        Text("• " + warning, color = Color(0xFFE6D8BC), style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    } else {
                        Text("未解析 · ボタンを押すとファイル情報を確認します。", color = muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        item { Spacer(Modifier.height(12.dp)) }
    }
}


@Composable
private fun FusionCoreInstalledModsCard(
    plugins: List<FusionCoreInstalledPlugin>,
    storageConfigured: Boolean,
    loading: Boolean,
    onRefresh: () -> Unit,
    onUninstall: (FusionCoreInstalledPlugin) -> Unit
) {
    Card(colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("FusionCore 導入済みMOD", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("実際のpluginsフォルダーを読み取り、アプリ管理対象だけ安全に削除できます。", color = muted, style = MaterialTheme.typography.bodySmall)
                }
                IconButton(onClick = onRefresh, enabled = storageConfigured && !loading) {
                    Icon(Icons.Default.Refresh, contentDescription = "導入済みMODを再読み込み", tint = accent)
                }
            }
            when {
                !storageConfigured -> Text(
                    "ホーム画面でFusionCoreフォルダーを指定すると、導入済みMODを確認できます。",
                    color = Color(0xFFFFD58A),
                    style = MaterialTheme.typography.bodySmall
                )
                loading -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text("FusionCoreのMOD一覧を確認中…", color = muted, style = MaterialTheme.typography.bodySmall)
                }
                plugins.isEmpty() -> Text(
                    "導入済みMODは見つかりませんでした。DLLまたはAndroid対応MOD ZIPを取り込んで導入してください。",
                    color = muted,
                    style = MaterialTheme.typography.bodySmall
                )
                else -> plugins.forEachIndexed { index, plugin ->
                    if (index > 0) HorizontalDivider(color = Color(0xFF2B3852))
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(plugin.displayName, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(
                                    plugin.relativePath + " · " + plugin.fileCount + "ファイル · " + formatBytes(plugin.sizeBytes),
                                    color = muted,
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                            if (plugin.canUninstall) {
                                OutlinedButton(onClick = { onUninstall(plugin) }) {
                                    Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("削除")
                                }
                            }
                        }
                        Text(
                            plugin.status,
                            color = when {
                                plugin.canUninstall -> Color(0xFF7DD6C1)
                                plugin.isManagedByApp -> Color(0xFFFFD58A)
                                else -> muted
                            },
                            style = MaterialTheme.typography.labelSmall
                        )
                        if (plugin.isManagedByApp && !plugin.canUninstall) {
                            Text("ファイルの変更を確認したため、誤削除防止で削除を無効にしています。", color = Color(0xFFE6D8BC), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
            Text(
                "外部から手動で入れたMODは表示のみです。アプリ管理MODも、記録されたファイルのハッシュが一致した場合だけ削除できます。",
                color = muted,
                style = MaterialTheme.typography.labelSmall
            )
        }
    }
}

@Composable
private fun FusionCoreRuntimeReportCard(
    report: FusionCoreRuntimeReport?,
    loading: Boolean,
    storageConfigured: Boolean,
    onInspect: () -> Unit
) {
    val context = LocalContext.current
    Card(colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("FusionCore 実行ログ診断", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("Among UsをFusionCoreから起動した後、ログからMODの検出・読み込みエラーを確認します。", color = muted, style = MaterialTheme.typography.bodySmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = onInspect, enabled = storageConfigured && !loading) {
                        Text(if (loading) "確認中…" else "ログを確認")
                    }
                    if (report != null) {
                        OutlinedButton(
                            onClick = {
                                val diagnostic = buildString {
                                    append("FusionCore runtime diagnostic\n")
                                    append("Status: ").append(report.status).append("\n")
                                    append(report.details).append("\n")
                                    report.sourceFileName?.let { append("Log: ").append(it).append("\n") }
                                    report.pluginsDiscovered?.let { append("Plugins discovered: ").append(it).append("\n") }
                                    if (report.pluginLoadAttempts.isNotEmpty()) {
                                        append("Plugin load attempts:\n")
                                        report.pluginLoadAttempts.forEach { append("- ").append(it).append("\n") }
                                    }
                                    if (report.pluginLoadFailures.isNotEmpty()) {
                                        append("Plugin load failures:\n")
                                        report.pluginLoadFailures.forEach { append("- ").append(it).append("\n") }
                                    }
                                    if (report.errorLines.isNotEmpty()) {
                                        append("Errors / warnings:\n")
                                        report.errorLines.forEach { append(it).append("\n") }
                                    }
                                    if (report.crashExcerpt.isNotBlank()) {
                                        append("Crash excerpt:\n").append(report.crashExcerpt).append("\n")
                                    }
                                    if (report.logExcerpt.isNotBlank()) {
                                        append("BepInEx log excerpt:\n").append(report.logExcerpt).append("\n")
                                    }
                                }
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                if (clipboard != null) {
                                    clipboard.setPrimaryClip(ClipData.newPlainText("FusionCore diagnostic", diagnostic))
                                    Toast.makeText(context, "診断内容をコピーしました。", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(context, "クリップボードを利用できません。", Toast.LENGTH_SHORT).show()
                                }
                            }
                        ) {
                            Text("診断をコピー")
                        }
                    }
                }
            }
            Text(
                "内蔵経路の確認：上の「内蔵ランタイムでAmong Usを起動」を押す → ゲーム起動後にこの画面へ戻る →「ログを確認」。外部FusionCoreの場合は、FusionCoreからAmong Usを起動して同じようにログを確認します。",
                color = Color(0xFFFFD58A),
                style = MaterialTheme.typography.bodySmall
            )
            when {
                !storageConfigured -> Text("先にホーム画面でFusionCoreフォルダーを指定してください。", color = muted, style = MaterialTheme.typography.bodySmall)
                loading -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text("BepInEx / FusionCoreのログを読み取り中…", color = muted, style = MaterialTheme.typography.bodySmall)
                }
                report == null -> Text("まだログ診断を実行していません。ゲーム起動後に「ログを確認」を押してください。", color = muted, style = MaterialTheme.typography.bodySmall)
                else -> {
                    val hasIssues = report.pluginLoadFailures.isNotEmpty() || report.errorLines.isNotEmpty()
                    Text(report.status, color = if (hasIssues) Color(0xFFFF8A80) else Color(0xFFFFD58A), fontWeight = FontWeight.Bold)
                    Text(report.details, color = muted, style = MaterialTheme.typography.bodySmall)
                    report.sourceFileName?.let { Text("BepInExログ：" + it, color = muted, style = MaterialTheme.typography.labelSmall) }
                    report.lastModified?.let { timestamp ->
                        Text("更新：" + DateFormat.getDateTimeInstance().format(Date(timestamp)), color = muted, style = MaterialTheme.typography.labelSmall)
                    }
                    report.pluginsDiscovered?.let { Text("検出されたプラグイン：" + it + "件", color = muted, style = MaterialTheme.typography.bodySmall) }
                    if (report.pluginLoadAttempts.isNotEmpty()) {
                        Text("読み込み開始", fontWeight = FontWeight.SemiBold)
                        report.pluginLoadAttempts.take(20).forEach { name ->
                            Text("• " + name, color = muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (report.pluginLoadFailures.isNotEmpty() || report.errorLines.isNotEmpty()) {
                        HorizontalDivider(color = Color(0xFF2B3852))
                        Text("失敗・警告", color = Color(0xFFFF8A80), fontWeight = FontWeight.SemiBold)
                        report.pluginLoadFailures.take(12).forEach { name ->
                            Text("• " + name, color = Color(0xFFFFB4AB), style = MaterialTheme.typography.bodySmall)
                        }
                        report.errorLines.take(12).forEach { line ->
                            Text(line, color = muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    report.crashLogName?.let { name ->
                        HorizontalDivider(color = Color(0xFF2B3852))
                        Text("FusionCore異常ログ：" + name, color = Color(0xFFFF8A80), fontWeight = FontWeight.SemiBold)
                        if (report.crashExcerpt.isNotBlank()) Text(report.crashExcerpt, color = muted, style = MaterialTheme.typography.bodySmall, maxLines = 12, overflow = TextOverflow.Ellipsis)
                    }
                    if (report.logExcerpt.isNotBlank()) {
                        HorizontalDivider(color = Color(0xFF2B3852))
                        Text("最新ログ抜粋", fontWeight = FontWeight.SemiBold)
                        Text(report.logExcerpt, color = muted, style = MaterialTheme.typography.labelSmall, maxLines = 20, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Text("この結果は読み込まれたログの記録です。ゲーム内機能が正常に働くかどうかの最終確認には、実際のプレイテストが必要です。", color = muted, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun FusionCoreAssemblyCompatibilityCard(
    report: FusionCoreAssemblyCompatibilityReport?,
    loading: Boolean,
    storageConfigured: Boolean,
    onInspect: () -> Unit
) {
    Card(colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("FusionCore DLL依存関係照合", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("core・interop・plugins内のmanaged DLLを読み取り、Assembly名・型・メソッド参照を照合します。", color = muted, style = MaterialTheme.typography.bodySmall)
                }
                OutlinedButton(onClick = onInspect, enabled = storageConfigured && !loading) {
                    Text(if (loading) "照合中…" else "DLLを照合")
                }
            }
            when {
                !storageConfigured -> Text(
                    "先にホーム画面でFusionCoreフォルダーを指定してください。",
                    color = Color(0xFFFFD58A),
                    style = MaterialTheme.typography.bodySmall
                )
                loading -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text("FusionCoreのDLLメタデータを読み取り中…", color = muted, style = MaterialTheme.typography.bodySmall)
                }
                report == null -> Text(
                    "まだ照合していません。「DLLを照合」を押すと、端末のFusionCoreフォルダーを読み取り専用で検査します。",
                    color = muted,
                    style = MaterialTheme.typography.bodySmall
                )
                else -> {
                    val hasFindings = report.findings.isNotEmpty() || report.apiFindings.isNotEmpty() ||
                        report.uninspectedFiles.isNotEmpty()
                    Text(
                        report.status,
                        color = if (hasFindings) Color(0xFFFFD58A) else Color(0xFF7DD6C1),
                        fontWeight = FontWeight.Bold
                    )
                    Text(report.details, color = muted, style = MaterialTheme.typography.bodySmall)
                    report.snrReadiness?.let { snr ->
                        HorizontalDivider(color = Color(0xFF2B3852))
                        Text("SuperNewRoles × FusionCore 直接起動チェック", fontWeight = FontWeight.SemiBold)
                        Text(
                            snr.status,
                            color = if (snr.staticChecksPassed) Color(0xFF7DD6C1) else Color(0xFFFFD58A),
                            fontWeight = FontWeight.Bold
                        )
                        Text(snr.details, color = muted, style = MaterialTheme.typography.bodySmall)
                        if (snr.pluginFiles.isNotEmpty()) {
                            Text(
                                "検出DLL：" + snr.pluginFiles.joinToString(" / "),
                                color = muted,
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                        if (snr.missingRuntimeAssemblies.isNotEmpty()) {
                            Text(
                                "ローダー未検出候補：" + snr.missingRuntimeAssemblies.joinToString(" / "),
                                color = Color(0xFFFFD58A),
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                        snr.notes.forEach { note ->
                            Text("• " + note, color = muted, style = MaterialTheme.typography.labelSmall)
                        }
                        Text(
                            "この診断は静的検査です。FusionCoreからの起動・SNRのロード・ゲーム内機能の成功は実機ログで確認してください。",
                            color = Color(0xFFFFD58A),
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                    if (report.searchedFolders.isNotEmpty()) {
                        Text("確認フォルダー：" + report.searchedFolders.joinToString(" / "), color = muted, style = MaterialTheme.typography.labelSmall)
                    }
                    if (report.findings.isNotEmpty()) {
                        HorizontalDivider(color = Color(0xFF2B3852))
                        Text("依存関係の確認項目", fontWeight = FontWeight.SemiBold)
                        report.findings.take(16).forEach { finding ->
                            val label = when (finding.type) {
                                jp.androidmodmanager.data.AssemblyDependencyFindingType.NOT_FOUND_IN_SCANNED_FOLDERS -> "未検出候補"
                                jp.androidmodmanager.data.AssemblyDependencyFindingType.VERSION_MISMATCH -> "バージョン差"
                                jp.androidmodmanager.data.AssemblyDependencyFindingType.DUPLICATE_ASSEMBLY_IDENTITY -> "同名DLLの複数バージョン"
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(label + "： " + finding.dependencyName, color = Color(0xFFFFD58A), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                                Text(
                                    finding.pluginFile + " · 要求 " + finding.requiredVersion +
                                        " · 検出 " + finding.availableVersions.joinToString(" / ").ifBlank { "なし" },
                                    color = muted,
                                    style = MaterialTheme.typography.labelSmall
                                )
                                Text(finding.note, color = muted, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        if (report.findings.size > 16) {
                            Text("ほか " + (report.findings.size - 16) + "件の確認項目があります。", color = muted, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    if (report.apiFindings.isNotEmpty()) {
                        HorizontalDivider(color = Color(0xFF2B3852))
                        Text("型・メソッドAPIの不一致候補", fontWeight = FontWeight.SemiBold)
                        report.apiFindings.take(20).forEach { finding ->
                            val label = when (finding.type) {
                                jp.androidmodmanager.data.FusionCoreApiFindingType.TYPE_NOT_FOUND_IN_SCANNED_ASSEMBLY -> "参照型が見つからない候補"
                                jp.androidmodmanager.data.FusionCoreApiFindingType.METHOD_NOT_FOUND_ON_DECLARING_TYPE -> "参照メソッドが見つからない候補"
                                jp.androidmodmanager.data.FusionCoreApiFindingType.FIELD_NOT_FOUND_ON_DECLARING_TYPE -> "参照フィールドが見つからない候補"
                                jp.androidmodmanager.data.FusionCoreApiFindingType.METHOD_SIGNATURE_MISMATCH -> "メソッド署名が一致しない候補"
                                jp.androidmodmanager.data.FusionCoreApiFindingType.FIELD_SIGNATURE_MISMATCH -> "フィールド型が一致しない候補"
                                jp.androidmodmanager.data.FusionCoreApiFindingType.MEMBER_SIGNATURE_UNKNOWN -> "CLRメンバー署名を解析できず互換性未判定"
                                jp.androidmodmanager.data.FusionCoreApiFindingType.METHOD_NOT_ACCESSIBLE -> "メソッドのアクセス権が不足する候補"
                                jp.androidmodmanager.data.FusionCoreApiFindingType.FIELD_NOT_ACCESSIBLE -> "フィールドのアクセス権が不足する候補"
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    label + "： " + finding.declaringType +
                                        finding.memberName?.let { ".$it" }.orEmpty(),
                                    color = Color(0xFFFFD58A),
                                    fontWeight = FontWeight.SemiBold,
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                    finding.pluginFile + " · " + finding.assemblyName,
                                    color = muted,
                                    style = MaterialTheme.typography.labelSmall
                                )
                                Text(finding.note, color = muted, style = MaterialTheme.typography.labelSmall)
                                finding.requestedSignature?.let { signature ->
                                    Text(
                                        "参照シグネチャ：" + signature.take(220),
                                        color = muted,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                        }
                        if (report.apiFindings.size > 20) {
                            Text("ほか " + (report.apiFindings.size - 20) + "件のAPI確認項目があります。", color = muted, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    if (report.uninspectedFiles.isNotEmpty()) {
                        HorizontalDivider(color = Color(0xFF2B3852))
                        Text("読み取り範囲外・解析できなかったDLL", color = Color(0xFFFFD58A), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                        report.uninspectedFiles.take(8).forEach { file ->
                            Text("• " + file, color = muted, style = MaterialTheme.typography.labelSmall)
                        }
                        if (report.uninspectedFiles.size > 8) {
                            Text("ほか " + (report.uninspectedFiles.size - 8) + "件", color = muted, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    report.scannedAt.let { timestamp ->
                        Text("照合日時：" + DateFormat.getDateTimeInstance().format(Date(timestamp)), color = muted, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            Text(
                "DLLは実行せずメタデータだけを読み取ります。対応するCLR署名形式はオーバーロード・引数・戻り値・ジェネリック数・可視性まで比較しますが、未対応署名や継承・インターフェース・型転送・ロード順は判定不能として残します。不一致候補は実行失敗の確定ではありません。",
                color = Color(0xFFFFD58A),
                style = MaterialTheme.typography.labelSmall
            )
        }
    }
}

@Composable
private fun CompatibilitySummaryCard(
    profileName: String?,
    report: ProfileCompatibilityReport,
    onAddDependencies: (List<String>) -> Unit
) {
    var dependencyGraphExpanded by remember { mutableStateOf(false) }
    val stateLabel = when (report.state) {
        CompatibilityState.COMPATIBLE -> "互換性上の競合なし"
        CompatibilityState.INCOMPATIBLE -> "競合あり・適用不可"
        CompatibilityState.UNKNOWN -> "判定保留・情報不足"
    }
    val stateColor = when (report.state) {
        CompatibilityState.COMPATIBLE -> Color(0xFF7DD6C1)
        CompatibilityState.INCOMPATIBLE -> Color(0xFFFF8A80)
        CompatibilityState.UNKNOWN -> Color(0xFFFFD58A)
    }
    Card(colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("プロファイル診断", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(profileName?.let { "対象：$it" } ?: "対象プロファイル：未選択", color = muted, style = MaterialTheme.typography.bodySmall)
            Text(stateLabel, color = stateColor, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("対象 " + report.moduleCount + "件", color = muted, style = MaterialTheme.typography.bodySmall)
                Text("依存 " + report.dependencyCount + "件", color = muted, style = MaterialTheme.typography.bodySmall)
                Text("未解決 " + report.unresolvedDependencyCount + "件", color = muted, style = MaterialTheme.typography.bodySmall)
            }
            if (report.dependencyGraph.nodes.any { it.isProfileRoot }) {
                HorizontalDivider(color = Color(0xFF2B3852))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("依存関係マップ", fontWeight = FontWeight.SemiBold)
                        Text("必要元から依存先へのつながりを表示します。", color = muted, style = MaterialTheme.typography.labelSmall)
                    }
                    OutlinedButton(onClick = { dependencyGraphExpanded = !dependencyGraphExpanded }) {
                        Text(if (dependencyGraphExpanded) "閉じる" else "表示")
                    }
                }
                if (dependencyGraphExpanded) {
                    val graphNodesById = report.dependencyGraph.nodes.associateBy { it.id }
                    if (report.dependencyGraph.edges.isEmpty()) {
                        Text("依存関係を読み取れるマニフェストがありません。", color = muted, style = MaterialTheme.typography.bodySmall)
                    } else {
                        Text("矢印の左側が必要とするMOD、右側が依存先です。", color = muted, style = MaterialTheme.typography.labelSmall)
                        report.dependencyGraph.edges.take(100).forEach { edge ->
                            val sourceNode = graphNodesById[edge.fromNodeId]
                            val targetNode = graphNodesById[edge.toNodeId]
                            val statusText = when (targetNode?.status) {
                                DependencyGraphStatus.IN_PROFILE -> "プロファイル登録済み"
                                DependencyGraphStatus.AVAILABLE_LOCALLY -> "端末内にあり・未登録"
                                DependencyGraphStatus.MISSING -> "ファイル未検出"
                                DependencyGraphStatus.AMBIGUOUS -> "候補が複数"
                                DependencyGraphStatus.VERSION_MISMATCH -> "バージョン不一致"
                                DependencyGraphStatus.UNKNOWN, null -> "判定不明"
                            }
                            val statusColor = when (targetNode?.status) {
                                DependencyGraphStatus.IN_PROFILE -> Color(0xFF7DD6C1)
                                DependencyGraphStatus.AVAILABLE_LOCALLY -> accent
                                DependencyGraphStatus.MISSING, DependencyGraphStatus.AMBIGUOUS, DependencyGraphStatus.VERSION_MISMATCH -> Color(0xFFFF8A80)
                                DependencyGraphStatus.UNKNOWN, null -> Color(0xFFFFD58A)
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    (sourceNode?.label ?: "不明") + "  →  " + (targetNode?.label ?: "不明"),
                                    fontWeight = FontWeight.SemiBold,
                                    style = MaterialTheme.typography.bodySmall
                                )
                                val detail = buildString {
                                    append("必要版: ")
                                    append(edge.versionConstraint.ifBlank { "指定なし" })
                                    if (edge.optional) append(" · 任意依存")
                                    if (edge.isCycle) append(" · 循環参照")
                                }
                                Text(detail, color = muted, style = MaterialTheme.typography.labelSmall)
                                Text(statusText, color = statusColor, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        if (report.dependencyGraph.edges.size > 100) {
                            Text("表示上限により残り " + (report.dependencyGraph.edges.size - 100) + "件を省略しました。", color = muted, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
            if (report.dependencySuggestions.isNotEmpty()) {
                HorizontalDivider(color = Color(0xFF2B3852))
                Text("端末内にある不足依存MOD", fontWeight = FontWeight.SemiBold)
                report.dependencySuggestions.take(6).forEach { suggestion ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(suggestion.modName, color = accent, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            suggestion.fileName + " · " + (suggestion.version ?: "バージョン不明") +
                                " · 必要元 " + suggestion.requiredBy,
                            color = muted,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
                if (report.dependencySuggestions.size > 6) {
                    Text("ほか " + (report.dependencySuggestions.size - 6) + "件", color = muted, style = MaterialTheme.typography.labelSmall)
                }
                Button(
                    onClick = { onAddDependencies(report.dependencySuggestions.map { it.fileId }) },
                    enabled = profileName != null,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("不足依存MODをまとめてプロファイルに追加（" + report.dependencySuggestions.size + "件）")
                }
            }
            if (report.loaderDeclarations.isNotEmpty()) {
                Text("宣言ローダー：${report.loaderDeclarations.joinToString(" / ")}", color = muted, style = MaterialTheme.typography.bodySmall)
                Text("ローダー名はマニフェストの宣言値です。端末への導入・動作確認済みという意味ではありません。", color = muted, style = MaterialTheme.typography.bodySmall)
            }
            if (report.issues.isEmpty()) {
                Text("検出可能な競合はありません。ただし、実機での動作保証ではありません。", color = muted, style = MaterialTheme.typography.bodySmall)
            } else {
                HorizontalDivider(color = Color(0xFF2B3852))
                report.issues.take(8).forEach { issue ->
                    val color = when (issue.level) {
                        jp.androidmodmanager.data.DiagnosticLevel.BLOCKING -> Color(0xFFFF8A80)
                        jp.androidmodmanager.data.DiagnosticLevel.UNKNOWN -> Color(0xFFFFD58A)
                        jp.androidmodmanager.data.DiagnosticLevel.WARNING -> muted
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(issue.title, color = color, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                        Text(issue.message, color = muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (report.issues.size > 8) {
                    Text("ほか ${report.issues.size - 8}件の指摘があります。", color = muted, style = MaterialTheme.typography.labelSmall)
                }
            }
            Text("この診断は読み取れた情報に基づく静的判定です。MODの実行・ゲームへの適用は行いません。", color = Color(0xFFFFD58A), style = MaterialTheme.typography.labelSmall)
        }
    }
}

private fun platformNotice(fileType: String): String = when (fileType) {
    "DLL" -> "DLL形式です。managed .NETアセンブリはFusionCoreに導入できる場合がありますが、Android対応やゲーム版との互換性は別途確認が必要です。"
    "APK" -> "Androidアプリパッケージです。Among Us用MODかどうかは別途確認が必要です。"
    "ZIP" -> "圧縮ファイルです。内部の構成を解析してから対応可否を判断してください。"
    "JSON", "XML" -> "設定・マニフェスト候補です。読み取り成功はゲーム互換性を保証しません。"
    "ARCHIVE" -> "この圧縮形式の内部解析にはまだ対応していません。"
    else -> "対応プラットフォームは未確認です。"
}

@Composable
private fun MetadataLine(label: String, value: String) {
    Row(verticalAlignment = Alignment.Top) {
        Text(label, color = muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(88.dp))
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ProfilesPage(
    profiles: List<ModProfile>,
    files: List<ImportedFile>,
    selectedProfileId: String?,
    profileFileIds: Set<String>,
    onSelect: (String) -> Unit,
    onCreate: (String) -> Unit,
    onActivate: (String) -> Unit,
    onDelete: (String) -> Unit,
    onToggleFile: (String, Boolean) -> Unit,
    onBackup: () -> Unit,
    onRestore: () -> Unit
) {
    var newProfileName by remember { mutableStateOf("") }
    val selectedProfile = profiles.firstOrNull { it.id == selectedProfileId }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("MODプロファイル", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("ファイルの組み合わせをプロファイルとして保存できます。切り替えはこのアプリ内の整理状態だけに反映され、Among Us本体には適用されません。", color = muted, style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        value = newProfileName,
                        onValueChange = { newProfileName = it.take(40) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("新しいプロファイル名") }
                    )
                    Button(
                        onClick = {
                            onCreate(newProfileName.trim())
                            newProfileName = ""
                        },
                        enabled = newProfileName.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("プロファイルを作成") }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onBackup, enabled = selectedProfile != null, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.Archive, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("バックアップ")
                        }
                        OutlinedButton(onClick = onRestore, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("復元")
                        }
                    }
                }
            }
        }

        if (profiles.isEmpty()) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(18.dp)) {
                    Text("プロファイルはまだありません。名前を入力して作成してください。", Modifier.padding(18.dp), color = muted)
                }
            }
        } else {
            item { Text("保存済みプロファイル", fontWeight = FontWeight.Bold) }
            items(profiles, key = { it.id }) { profile ->
                Card(colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(profile.name, fontWeight = FontWeight.SemiBold)
                                Text(if (profile.isActive) "アプリ内の既定プロファイル" else "保存済み", color = muted, style = MaterialTheme.typography.bodySmall)
                            }
                            if (profile.isActive) {
                                Text("既定", color = Color(0xFF7DD6C1), style = MaterialTheme.typography.labelMedium)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { onSelect(profile.id) }, modifier = Modifier.weight(1f)) {
                                Text(if (profile.id == selectedProfileId) "選択中" else "内容を見る")
                            }
                            if (!profile.isActive) {
                                OutlinedButton(onClick = { onActivate(profile.id) }) { Text("既定にする") }
                            }
                            IconButton(onClick = { onDelete(profile.id) }) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = "プロファイルを削除", tint = muted)
                            }
                        }
                    }
                }
            }
        }

        if (selectedProfile != null) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(selectedProfile.name + " のファイル構成", fontWeight = FontWeight.Bold)
                        Text(profileFileIds.size.toString() + "件のファイルを登録中", color = muted, style = MaterialTheme.typography.bodySmall)
                        Text("チェックを変更すると自動保存されます。", color = muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (files.isEmpty()) {
                item { Text("先にファイルを取り込んでください。", color = muted) }
            } else {
                items(files, key = { it.id }) { file ->
                    Card(colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = file.id in profileFileIds,
                                onCheckedChange = { checked -> onToggleFile(file.id, checked) }
                            )
                            Column(Modifier.weight(1f)) {
                                Text(file.displayName, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(file.fileType + " · " + formatBytes(file.sizeBytes), color = muted, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun PlaceholderPage(title: String, description: String, note: String) {
    Column(
        Modifier.fillMaxSize().padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.Start
    ) {
        Icon(Icons.Default.Info, contentDescription = null, tint = accent, modifier = Modifier.size(42.dp))
        Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text(description, color = muted)
        Card(colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(18.dp)) {
            Text(note, Modifier.padding(18.dp), color = Color(0xFFE6D8BC))
        }
        Text("この画面の機能は今後の開発予定です。未実装の機能を実装済みとして表示しません。", color = muted, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SettingsPage(fileCount: Int) {
    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("アプリ情報", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Card(colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text("Among Us MOD Manager")
                Text("Version " + BuildConfig.VERSION_NAME, color = muted)
                Text("保存ファイル：" + fileCount + "件", color = muted)
                HorizontalDivider(color = Color(0xFF2B3852))
                Text("保存先：このアプリ専用の内部ストレージ", color = muted, style = MaterialTheme.typography.bodySmall)
                Text("ファイルの取り込みと書き出しにはAndroid標準のファイル選択機能を使います。", color = muted, style = MaterialTheme.typography.bodySmall)
            }
        }
        Text("プロファイル・バックアップ、GitHubリリース管理、依存関係診断、Starlight公開カタログ連携、FusionCoreへのDLL / ZIP / AUMOD導入、内蔵ランタイムのビルド統合に対応しました。内蔵ランタイムとMODの実機動作はまだ未確認です。", color = muted)
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return bytes.toString() + " B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var index = -1
    do {
        value /= 1024.0
        index++
    } while (value >= 1024.0 && index < units.lastIndex)
    return String.format(Locale.JAPAN, "%.1f %s", value, units[index])
}
