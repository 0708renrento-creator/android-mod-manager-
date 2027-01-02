package jp.androidmodmanager.data

/**
 * Read-only interpretation of FusionCore's BepInEx disk log.
 * It reports what the loader recorded; it does not claim that a mod's features work in-game.
 */
data class FusionCoreRuntimeReport(
    val status: String,
    val details: String,
    val sourceFileName: String?,
    val lastModified: Long?,
    val startupComplete: Boolean,
    val pluginsDiscovered: Int?,
    val pluginLoadAttempts: List<String>,
    val pluginLoadFailures: List<String>,
    val errorLines: List<String>,
    val crashLogName: String?,
    val crashExcerpt: String,
    val logExcerpt: String
)

object FusionCoreRuntimeLogAnalyzer {
    private val discoveredRegex = Regex("""(\d+)\s+plugins?\s+to load""", RegexOption.IGNORE_CASE)
    private val attemptRegex = Regex("""Loading\s+\[([^\]]+)]""", RegexOption.IGNORE_CASE)
    private val failureRegex = Regex(
        """(?:Error loading|Could not load|Skipping)\s+\[([^\]]+)]""",
        RegexOption.IGNORE_CASE
    )

    fun analyze(
        logText: String?,
        sourceFileName: String? = null,
        lastModified: Long? = null,
        crashLogName: String? = null,
        crashLogText: String? = null
    ): FusionCoreRuntimeReport {
        val crashExcerpt = crashLogText.orEmpty().lines().takeLast(30).joinToString("\n").takeLast(MAX_EXCERPT_CHARS)
        if (logText.isNullOrBlank()) {
            val hasCrash = !crashLogText.isNullOrBlank()
            return FusionCoreRuntimeReport(
                status = if (hasCrash) "BepInExログなし・FusionCore異常ログあり" else "BepInExログなし",
                details = if (hasCrash) {
                    "BepInExのLogOutput.logは見つかりませんでしたが、FusionCore側のクラッシュ・終了ログを検出しました。"
                } else {
                    "ゲームをFusionCoreから一度起動して戻ってください。ログが作られない場合はBepInExのDiskLogging設定やFusionCoreの起動状態を確認してください。"
                },
                sourceFileName = sourceFileName,
                lastModified = lastModified,
                startupComplete = false,
                pluginsDiscovered = null,
                pluginLoadAttempts = emptyList(),
                pluginLoadFailures = emptyList(),
                errorLines = emptyList(),
                crashLogName = crashLogName,
                crashExcerpt = crashExcerpt,
                logExcerpt = ""
            )
        }

        val allLines = logText.lineSequence().toList()
        val lastChainloaderStart = allLines.indexOfLast {
            it.contains("Chainloader initialized", ignoreCase = true)
        }
        val relevantLines = if (lastChainloaderStart >= 0) allLines.drop(lastChainloaderStart) else allLines
        val discovered = discoveredRegex.findAll(relevantLines.joinToString("\n"))
            .lastOrNull()?.groupValues?.getOrNull(1)?.toIntOrNull()
        val attempts = relevantLines.mapNotNull { line ->
            attemptRegex.find(line)?.groupValues?.getOrNull(1)?.trim()?.takeIf(String::isNotBlank)
        }.distinct().takeLast(MAX_PLUGINS)
        val failures = relevantLines.mapNotNull { line ->
            failureRegex.find(line)?.groupValues?.getOrNull(1)?.trim()?.takeIf(String::isNotBlank)
        }.distinct().takeLast(MAX_PLUGINS)
        val errorLines = relevantLines.filter { line ->
            line.contains("Error loading", ignoreCase = true) ||
                line.contains("Could not load", ignoreCase = true) ||
                line.contains("Fatal", ignoreCase = true) ||
                line.contains("Error occurred loading plugins", ignoreCase = true) ||
                line.contains("Failed to initialize", ignoreCase = true)
        }.takeLast(MAX_ERROR_LINES).map { it.take(MAX_LINE_CHARS) }
        val warnings = relevantLines.filter { line ->
            line.contains("incompatible", ignoreCase = true) ||
                line.contains("missing dependencies", ignoreCase = true) ||
                line.contains("wrong version of BepInEx", ignoreCase = true) ||
                line.contains("newer version exists", ignoreCase = true)
        }.takeLast(MAX_ERROR_LINES).map { it.take(MAX_LINE_CHARS) }
        // Fail closed: an old completion marker without an initialization marker in
        // the selected log segment is not enough to prove the current loader startup.
        val startupComplete = lastChainloaderStart >= 0 && relevantLines.any {
            it.contains("Chainloader startup complete", ignoreCase = true)
        }

        val status = when {
            startupComplete && (failures.isNotEmpty() || errorLines.isNotEmpty()) ->
                "Chainloader完了・読み込みエラーあり"
            startupComplete && discovered == 0 ->
                "Chainloader完了・プラグイン未検出"
            startupComplete && attempts.isEmpty() ->
                "Chainloader完了・読み込み対象なし"
            startupComplete ->
                "Chainloader完了・ログ上の明確な失敗なし"
            errorLines.isNotEmpty() || warnings.isNotEmpty() ->
                "起動途中のエラーまたは警告を検出"
            else ->
                "起動ログあり・Chainloader未完了"
        }

        val details = buildString {
            if (discovered != null) append("検出対象：").append(discovered).append("件。")
            if (attempts.isNotEmpty()) append(" 読み込み開始記録：").append(attempts.size).append("件。")
            if (failures.isNotEmpty()) append(" 失敗記録：").append(failures.size).append("件。")
            if (!startupComplete) append(" Chainloaderの完了記録はありません。")
            if (startupComplete && errorLines.isEmpty() && failures.isEmpty()) {
                append(" ログ上で明確な読み込みエラーは見つかりませんでした。")
            }
            append(" これは起動ログの判定であり、MOD機能がゲーム内で正常動作した保証ではありません。")
        }

        val logExcerpt = relevantLines.takeLast(MAX_LOG_LINES)
            .joinToString("\n")
            .takeLast(MAX_EXCERPT_CHARS)

        return FusionCoreRuntimeReport(
            status = status,
            details = details,
            sourceFileName = sourceFileName,
            lastModified = lastModified,
            startupComplete = startupComplete,
            pluginsDiscovered = discovered,
            pluginLoadAttempts = attempts,
            pluginLoadFailures = failures,
            errorLines = (errorLines + warnings).distinct().takeLast(MAX_ERROR_LINES),
            crashLogName = crashLogName,
            crashExcerpt = crashExcerpt,
            logExcerpt = logExcerpt
        )
    }

    private const val MAX_PLUGINS = 100
    private const val MAX_ERROR_LINES = 30
    private const val MAX_LINE_CHARS = 700
    private const val MAX_LOG_LINES = 80
    private const val MAX_EXCERPT_CHARS = 12_000
}