package jp.androidmodmanager.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import jp.androidmodmanager.data.FileRepository
import jp.androidmodmanager.data.ImportedFile
import jp.androidmodmanager.data.ModMetadata
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale

private val appBackground = Color(0xFF0B1020)
private val panelColor = Color(0xFF151E32)
private val accent = Color(0xFF8AA4FF)
private val muted = Color(0xFF9BA8C1)

private enum class Page(val label: String) {
    HOME("ホーム"), FILES("ファイル"), MODS("MOD管理"), PROFILES("プロファイル"), SETTINGS("設定")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModManagerApp(repository: FileRepository) {
    val files by repository.observeFiles().collectAsState(initial = emptyList())
    val analyses by repository.observeMetadata().collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var page by remember { mutableStateOf(Page.HOME) }
    var search by remember { mutableStateOf("") }
    var pendingDelete by remember { mutableStateOf<ImportedFile?>(null) }
    var analyzingFileId by remember { mutableStateOf<String?>(null) }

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
    val launchPicker = { picker.launch(arrayOf("*/*")) }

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
                    Page.HOME -> HomePage(files, { page = Page.FILES }, launchPicker)
                    Page.FILES -> FilesPage(
                        files = files,
                        search = search,
                        onSearch = { search = it },
                        onDelete = { pendingDelete = it },
                        onExtract = { file ->
                            scope.launch {
                                try {
                                    val folder = repository.extractZip(file.id)
                                    snackbar.showSnackbar("ZIPを展開しました：" + folder.name)
                                } catch (error: Exception) {
                                    snackbar.showSnackbar("展開できませんでした：" + (error.message ?: "不明なエラー"))
                                }
                            }
                        }
                    )
                    Page.MODS -> ModManagementPage(
                        files = files,
                        analyses = analyses.associateBy { it.fileId },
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
                        }
                    )
                    Page.PROFILES -> PlaceholderPage(
                        title = "プロファイル",
                        description = "ゲーム環境ごとのMOD構成を保存・切り替える機能をPhase 4で追加します。",
                        note = "現段階では設定データを変更しません。"
                    )
                    Page.SETTINGS -> SettingsPage(files.size)
                }
            }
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
                            repository.deleteFile(target.id)
                            snackbar.showSnackbar("ファイルを削除しました")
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
private fun HomePage(files: List<ImportedFile>, onOpenFiles: () -> Unit, onImport: () -> Unit) {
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
                    Text("外部ストレージやダウンロードからファイルを取り込み、アプリ内で安全に管理できます。", color = muted)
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
        item {
            Card(colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = Color(0xFF7DD6C1))
                        Spacer(Modifier.width(8.dp))
                        Text("実装済み機能 · Phase 1 / 2", fontWeight = FontWeight.Bold)
                    }
                    FeatureLine("ファイル選択・複数取り込み")
                    FeatureLine("SHA-256による重複チェック")
                    FeatureLine("ZIPの安全な展開")
                    FeatureLine("APK / DLL / JSON / XMLの分類")
                    FeatureLine("ファイル一覧・検索・削除")
                    FeatureLine("DLLのPE形式・CPU種別・.NET情報解析")
                    FeatureLine("ZIP内のMODマニフェスト候補の解析")
                    FeatureLine("APKのパッケージ・バージョン情報解析")
                }
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF302B20)), shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("重要：ゲームへの適用について", fontWeight = FontWeight.Bold, color = Color(0xFFFFD58A))
                    Text("Androidでは、別アプリであるAmong Usの内部データを自由に変更できません。現在はファイル管理とメタデータ解析まで対応しています。MODの実行環境やゲームとの互換性は別途検証が必要です。", color = Color(0xFFE6D8BC), style = MaterialTheme.typography.bodySmall)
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
    onExtract: (ImportedFile) -> Unit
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
                    FileCard(file, { onDelete(file) }, { onExtract(file) })
                }
                item { Spacer(Modifier.height(12.dp)) }
            }
        }
    }
}

@Composable
private fun FileCard(file: ImportedFile, onDelete: () -> Unit, onExtract: () -> Unit) {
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
            if (file.fileType == "ZIP") {
                HorizontalDivider(color = Color(0xFF2B3852))
                if (file.extractedPath != null) {
                    Text("展開済み", color = Color(0xFF7DD6C1), style = MaterialTheme.typography.labelMedium)
                } else {
                    OutlinedButton(onClick = onExtract) {
                        Icon(Icons.Default.Archive, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("ZIPを展開")
                    }
                }
            }
        }
    }
}

@Composable
private fun ModManagementPage(
    files: List<ImportedFile>,
    analyses: Map<String, ModMetadata>,
    analyzingFileId: String?,
    onAnalyze: (ImportedFile) -> Unit
) {
    val candidates = files.filter { it.fileType in setOf("DLL", "ZIP", "APK", "JSON", "XML", "ARCHIVE") }
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = panelColor), shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("MODファイル解析", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("DLLのPE形式・CPU種別・.NET情報、ZIP内のマニフェスト候補、APKのパッケージ情報などを読み取ります。", color = muted)
                    Text("解析は情報の読み取りだけです。ファイルの実行・インストール・ゲームへの注入は行いません。", color = Color(0xFFFFD58A), style = MaterialTheme.typography.bodySmall)
                }
            }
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
                            metadata.detectedComponents.lines().take(8).forEach { line ->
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
private fun MetadataLine(label: String, value: String) {
    Row(verticalAlignment = Alignment.Top) {
        Text(label, color = muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(88.dp))
        Text(value, style = MaterialTheme.typography.bodySmall)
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
                Text("Version 0.2.0 · Phase 2", color = muted)
                Text("保存ファイル：" + fileCount + "件", color = muted)
                HorizontalDivider(color = Color(0xFF2B3852))
                Text("保存先：このアプリ専用の内部ストレージ", color = muted, style = MaterialTheme.typography.bodySmall)
                Text("端末のファイル選択機能を使うため、ストレージ全体へのアクセス権限は要求しません。", color = muted, style = MaterialTheme.typography.bodySmall)
            }
        }
        Text("今後の追加予定：バックアップ・復元、プロファイル、互換性情報、ログ。", color = muted)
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
