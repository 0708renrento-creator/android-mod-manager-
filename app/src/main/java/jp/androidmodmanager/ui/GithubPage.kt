package jp.androidmodmanager.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import jp.androidmodmanager.data.GithubDownloadResult
import jp.androidmodmanager.data.GithubRelease
import jp.androidmodmanager.data.GithubReleaseAsset
import jp.androidmodmanager.data.GithubRepositoryManager
import jp.androidmodmanager.data.GithubSource
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale

private val githubPanel = Color(0xFF151E32)
private val githubMuted = Color(0xFF9BA8C1)
private val githubAccent = Color(0xFF8AA4FF)

private data class PendingUnverifiedAsset(
    val source: GithubSource,
    val release: GithubRelease,
    val asset: GithubReleaseAsset
)

@Composable
fun GithubPage(manager: GithubRepositoryManager) {
    val sources by manager.observeSources().collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    var repositoryInput by remember { mutableStateOf("") }
    var tokenInput by remember { mutableStateOf("") }
    var tokenSaved by remember { mutableStateOf(manager.hasToken()) }
    var tokenExpanded by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var busyAsset by remember { mutableStateOf<String?>(null) }
    var pendingUnverified by remember { mutableStateOf<PendingUnverifiedAsset?>(null) }

    fun runDownload(source: GithubSource, release: GithubRelease, asset: GithubReleaseAsset) {
        scope.launch {
            busyAsset = source.fullName + "/" + asset.name
            try {
                val result: GithubDownloadResult = manager.importReleaseAsset(source, release, asset)
                status = when {
                    result.wasDuplicate && result.verified ->
                        "既存ファイルと重複していました。GitHub SHA-256検証済みです。"
                    result.wasDuplicate ->
                        "既存ファイルと重複していました。SHA-256の照合情報はありません。"
                    result.verified ->
                        "取得・SHA-256検証が完了しました：" + result.file.displayName
                    else ->
                        "取得しましたが、GitHub公表SHA-256がないため未検証です：" + result.file.displayName
                }
            } catch (error: Exception) {
                status = "取得できませんでした：" + (error.message ?: "不明なエラー")
            } finally {
                busyAsset = null
            }
        }
    }

    fun refreshAndMaybeCache(fullName: String) {
        scope.launch {
            busy = true
            try {
                val refreshed = manager.refreshRepository(fullName)
                status = if (refreshed.lastError != null) {
                    "更新確認に失敗しました：" + refreshed.lastError
                } else if (refreshed.autoCacheEnabled) {
                    val result = manager.autoCacheLatestReleaseAssets(fullName)
                    "更新確認・自動保存完了：新規 ${result.downloadedCount}件 / 重複 ${result.duplicateCount}件 / 対象外・保留 ${result.skippedCount}件"
                } else {
                    "更新確認しました：" + fullName
                }
            } catch (error: Exception) {
                status = "更新確認に失敗しました：" + (error.message ?: "不明なエラー")
            } finally {
                busy = false
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = githubPanel), shape = RoundedCornerShape(20.dp)) {
                Column(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    Text("GitHub MODソース", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        "公開・非公開リポジトリを登録し、正式リリースと配布ファイルを確認します。取得したMODはアプリ内に保存するだけで、自動実行やゲームへの適用はしません。",
                        color = githubMuted,
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = repositoryInput,
                        onValueChange = { repositoryInput = it.take(150) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("owner/repository") },
                        placeholder = { Text("example/among-us-mod") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii)
                    )
                    Button(
                        onClick = {
                            scope.launch {
                                busy = true
                                status = null
                                try {
                                    if (tokenInput.isNotBlank()) {
                                        manager.saveToken(tokenInput)
                                        tokenSaved = true
                                        tokenInput = ""
                                    }
                                    val added = manager.addRepository(repositoryInput)
                                    repositoryInput = ""
                                    status = if (added.lastError == null) {
                                        "リポジトリを登録しました：" + added.fullName
                                    } else {
                                        "リポジトリを登録しました。リリース確認に注意があります：" + added.lastError
                                    }
                                } catch (error: Exception) {
                                    status = "登録できませんでした：" + (error.message ?: "不明なエラー")
                                } finally {
                                    busy = false
                                }
                            }
                        },
                        enabled = !busy && repositoryInput.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Default.CloudDownload, contentDescription = null)
                        Spacer(Modifier.size(8.dp))
                        Text("リポジトリを登録")
                    }
                    HorizontalDivider(color = Color(0xFF2B3852))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("GitHubアクセストークン", fontWeight = FontWeight.SemiBold)
                            Text(
                                if (tokenSaved) "Android Keystoreで暗号化して保存中" else "公開リポジトリはトークンなしでも利用できます",
                                color = githubMuted,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        TextButton(onClick = { tokenExpanded = !tokenExpanded }) {
                            Text(if (tokenExpanded) "閉じる" else if (tokenSaved) "変更" else "設定")
                        }
                    }
                    if (tokenExpanded) {
                        OutlinedTextField(
                            value = tokenInput,
                            onValueChange = { tokenInput = it.take(500) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text("Fine-grained personal access token") },
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                        )
                        Text(
                            "非公開リポジトリには対象リポジトリの Contents: Read-only 権限を付けたFine-grained tokenを使用してください。トークンはこの端末内で暗号化保存し、チャットやログには表示しません。",
                            color = githubMuted,
                            style = MaterialTheme.typography.bodySmall
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    try {
                                        manager.saveToken(tokenInput)
                                        tokenSaved = true
                                        tokenInput = ""
                                        status = "トークンを暗号化して保存しました。"
                                    } catch (error: Exception) {
                                        status = error.message ?: "トークンを保存できませんでした。"
                                    }
                                },
                                enabled = tokenInput.isNotBlank()
                            ) { Text("安全に保存") }
                            OutlinedButton(
                                onClick = {
                                    manager.clearToken()
                                    tokenInput = ""
                                    tokenSaved = false
                                    status = "保存済みトークンを削除しました。"
                                },
                                enabled = tokenSaved
                            ) { Text("削除") }
                        }
                    }
                }
            }
        }

        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("登録済みリポジトリ", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text(sources.size.toString() + "件", color = githubMuted, style = MaterialTheme.typography.labelSmall)
                IconButton(
                    onClick = {
                        scope.launch {
                            busy = true
                            try {
                                var newlyCached = 0
                                var skipped = 0
                                for (source in sources) {
                                    val refreshed = manager.refreshRepository(source.fullName)
                                    if (refreshed.lastError == null && refreshed.autoCacheEnabled) {
                                        val result = manager.autoCacheLatestReleaseAssets(source.fullName)
                                        newlyCached += result.downloadedCount
                                        skipped += result.skippedCount
                                    }
                                }
                                status = "すべて更新確認：自動保存 ${newlyCached}件 / 対象外・保留 ${skipped}件"
                            } catch (error: Exception) {
                                status = "更新確認に失敗しました：" + (error.message ?: "不明なエラー")
                            } finally {
                                busy = false
                            }
                        }
                    },
                    enabled = !busy && sources.isNotEmpty()
                ) { Icon(Icons.Default.Refresh, contentDescription = "すべて更新確認") }
            }
        }

        if (sources.isEmpty()) {
            item { Text("まだ登録されていません。owner/repositoryを入力して追加してください。", color = githubMuted) }
        }

        items(sources, key = { it.fullName }) { source ->
            val release = manager.cachedRelease(source)
            Card(colors = CardDefaults.cardColors(containerColor = githubPanel), shape = RoundedCornerShape(18.dp)) {
                Column(
                    Modifier.fillMaxWidth().padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(source.fullName, fontWeight = FontWeight.SemiBold)
                            Text(
                                if (source.isPrivate) "非公開リポジトリ" else "公開リポジトリ",
                                color = githubMuted,
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                        if (source.updateAvailable) {
                            Text("更新あり", color = Color(0xFF7DD6C1), fontWeight = FontWeight.Bold)
                        }
                        IconButton(
                            onClick = { refreshAndMaybeCache(source.fullName) },
                            enabled = !busy
                        ) { Icon(Icons.Default.Refresh, contentDescription = "更新確認") }
                        IconButton(onClick = {
                            scope.launch { manager.removeRepository(source.fullName) }
                        }) { Icon(Icons.Default.DeleteOutline, contentDescription = "登録解除", tint = githubMuted) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("新リリースの自動保存", fontWeight = FontWeight.SemiBold)
                            Text(
                                if (source.autoCacheEnabled) "ON：条件を満たすZIPをバックグラウンド保存" else "OFF：手動で選んだファイルだけ保存",
                                color = githubMuted,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Switch(
                            checked = source.autoCacheEnabled,
                            onCheckedChange = { enabled ->
                                scope.launch {
                                    try {
                                        manager.setAutoCacheEnabled(source.fullName, enabled)
                                        status = if (enabled) "自動保存をONにしました：" + source.fullName else "自動保存をOFFにしました：" + source.fullName
                                    } catch (error: Exception) {
                                        status = error.message ?: "設定を保存できませんでした。"
                                    }
                                }
                            },
                            enabled = !busy
                        )
                    }
                    Text(
                        "自動保存の対象：SHA-256公表済みZIPのみ。1ファイル200MB以下、1回最大3件・400MB、GitHub取得ファイルの保存合計は最大1GBです。上限に達した場合は既存ファイルを整理してください。実行・ゲームへの適用はしません。",
                        color = githubMuted,
                        style = MaterialTheme.typography.labelSmall
                    )
                    if (source.lastCheckedAt > 0L) {
                        Text(
                            "最終確認：" + DateFormat.getDateTimeInstance().format(Date(source.lastCheckedAt)),
                            color = githubMuted,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                    source.lastError?.let {
                        Text(it, color = Color(0xFFFFD58A), style = MaterialTheme.typography.bodySmall)
                    }
                    if (source.updateAvailable) {
                        OutlinedButton(
                            onClick = { scope.launch { manager.acknowledgeUpdate(source.fullName) } },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("更新通知を確認済みにする") }
                    }
                    if (release != null) {
                        HorizontalDivider(color = Color(0xFF2B3852))
                        Text(
                            "正式リリース：" + release.name + " (" + release.tagName + ")",
                            color = githubAccent,
                            fontWeight = FontWeight.Bold
                        )
                        release.publishedAt?.let {
                            Text("公開日時：" + it, color = githubMuted, style = MaterialTheme.typography.labelSmall)
                        }
                        if (release.body.isNotBlank()) {
                            Text(
                                release.body.take(1200),
                                color = githubMuted,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 8,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (release.assets.isEmpty()) {
                            Text("配布ファイルはありません。Releaseページからソースコードを確認してください。", color = githubMuted, style = MaterialTheme.typography.bodySmall)
                        } else {
                            Text("配布ファイル", fontWeight = FontWeight.SemiBold)
                            release.assets.forEach { asset ->
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(asset.name, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        formatAssetSize(asset.sizeBytes) + " · " +
                                            if (asset.digest != null) "GitHub SHA-256あり" else "GitHub SHA-256未公表",
                                        color = githubMuted,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                    OutlinedButton(
                                        onClick = {
                                            if (asset.digest == null) {
                                                pendingUnverified = PendingUnverifiedAsset(source, release, asset)
                                            } else runDownload(source, release, asset)
                                        },
                                        enabled = busyAsset == null && !busy,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(if (asset.digest == null) "未検証で取り込む" else "SHA-256検証して取り込む")
                                    }
                                    if (busyAsset == source.fullName + "/" + asset.name) {
                                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                    }
                                }
                            }
                        }
                    } else if (source.lastError == null) {
                        Text("正式リリース情報はまだ取得されていません。", color = githubMuted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        status?.let {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = githubPanel), shape = RoundedCornerShape(14.dp)) {
                    Text(it, Modifier.padding(14.dp), color = githubMuted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        item {
            Text(
                "更新確認はネットワーク接続時に約6時間間隔で実行します。自動保存はリポジトリごとに有効化した場合だけ動作します。SHA-256未公表・非ZIP・サイズ上限超過のファイルは自動取得しません。",
                color = githubMuted,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(vertical = 10.dp)
            )
        }
    }

    pendingUnverified?.let { pending ->
        AlertDialog(
            onDismissRequest = { pendingUnverified = null },
            title = { Text("チェックサム未公表のファイルです") },
            text = {
                Text("このRelease assetにはGitHubのSHA-256 digestがありません。ダウンロード後にハッシュ値は計算しますが、配布元の値と照合できません。実行はせず、未検証として保存しますか？")
            },
            confirmButton = {
                Button(onClick = {
                    val selected = pending
                    pendingUnverified = null
                    runDownload(selected.source, selected.release, selected.asset)
                }) { Text("未検証で保存") }
            },
            dismissButton = { TextButton(onClick = { pendingUnverified = null }) { Text("キャンセル") } }
        )
    }
}

private fun formatAssetSize(bytes: Long): String {
    if (bytes < 1024) return bytes.toString() + " B"
    if (bytes < 1024L * 1024L) return String.format(Locale.getDefault(), "%.1f KB", bytes / 1024.0)
    if (bytes < 1024L * 1024L * 1024L) return String.format(Locale.getDefault(), "%.1f MB", bytes / (1024.0 * 1024.0))
    return String.format(Locale.getDefault(), "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
}
