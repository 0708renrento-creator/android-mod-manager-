package jp.androidmodmanager.data

import java.io.File
import java.util.zip.ZipFile

enum class FusionCoreLaunchPreflightLevel { READY, CAUTION, UNKNOWN, BLOCKED }

internal data class FusionCoreLaunchPreflightEvidence(
    val fusionCoreInstalled: Boolean,
    val fusionCoreLauncherAvailable: Boolean,
    val gameInstalled: Boolean,
    val gameLauncherAvailable: Boolean,
    val androidApiLevel: Int,
    val deviceAbis: List<String>,
    val gameIl2CppAbis: Set<String>,
    val gameApkScanComplete: Boolean,
    val gameApkScanNote: String? = null,
    val storageRootConfigured: Boolean,
    val selectorActivityExported: Boolean? = null,
    val bootstrapActivityExported: Boolean? = null
)

data class FusionCoreLaunchPreflightReport(
    val level: FusionCoreLaunchPreflightLevel,
    val headline: String,
    val details: String,
    val blockers: List<String>,
    val warnings: List<String>,
    val detectedGameIl2CppAbis: List<String>,
    val canOpenFusionCore: Boolean,
    val isGameLaunchCandidate: Boolean,
    val launchRouteSummary: String,
    val directBootstrapAvailable: Boolean
)

internal data class GameIl2CppAbiScanResult(
    val detectedAbis: Set<String>,
    val scannedArchiveCount: Int,
    val unreadableArchives: List<String>,
    val wasTruncated: Boolean
) {
    val isComplete: Boolean
        get() = scannedArchiveCount > 0 && unreadableArchives.isEmpty() && !wasTruncated
}

/** Reads APK ZIP central-directory names only. No native library or plugin is extracted or executed. */
internal object GameIl2CppAbiInspector {
    private val knownAbis = setOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
    private val libraryEntry = Regex("""lib/([^/]+)/libil2cpp\.so""")
    private const val MAX_TOTAL_ENTRIES = 100_000

    fun inspectApkPaths(paths: List<String>): GameIl2CppAbiScanResult =
        inspectApkFiles(paths.filter(String::isNotBlank).distinct().map(::File))

    fun inspectApkFiles(files: List<File>): GameIl2CppAbiScanResult {
        val detected = linkedSetOf<String>()
        val unreadable = mutableListOf<String>()
        var scanned = 0
        var entryCount = 0
        var truncated = false
        val uniqueFiles = files.distinctBy { it.absoluteFile.toPath().normalize().toString() }
        if (uniqueFiles.isEmpty()) unreadable += "APKパスなし"

        for (file in uniqueFiles) {
            if (!file.isFile) {
                unreadable += file.name.ifBlank { "不明なAPK" }
                continue
            }
            try {
                ZipFile(file).use { archive ->
                    scanned++
                    val entries = archive.entries()
                    while (entries.hasMoreElements()) {
                        if (entryCount >= MAX_TOTAL_ENTRIES) {
                            truncated = true
                            break
                        }
                        entryCount++
                        val entry = entries.nextElement()
                        if (entry.isDirectory) continue
                        val abi = libraryEntry.matchEntire(entry.name)?.groupValues?.getOrNull(1)
                        if (abi != null && abi in knownAbis) detected += abi
                    }
                }
            } catch (_: Exception) {
                unreadable += file.name.ifBlank { "読み取り不能なAPK" }
            }
            if (truncated) break
        }
        return GameIl2CppAbiScanResult(detected, scanned, unreadable.distinct(), truncated)
    }
}

object FusionCoreLaunchPreflightAnalyzer {
    const val REQUIRED_ABI = "arm64-v8a"
    const val FUSION_CORE_MIN_ANDROID_API = 24
    const val FUSION_CORE_TESTED_ANDROID_API = 30

    internal fun analyze(e: FusionCoreLaunchPreflightEvidence): FusionCoreLaunchPreflightReport {
        val blockers = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val unknowns = mutableListOf<String>()

        if (!e.fusionCoreInstalled) blockers += "FusionCoreがインストールされていません。"
        else if (!e.fusionCoreLauncherAvailable) blockers += "FusionCoreの起動用ランチャーActivityを確認できません。"
        when (e.selectorActivityExported) {
            true -> Unit
            false -> blockers += "FusionCoreのSelectorActivityが外部起動可能として公開されていません。"
            null -> unknowns += "FusionCoreのSelectorActivity公開状態を確認できません。"
        }
        when (e.bootstrapActivityExported) {
            false -> warnings += "BootstrapActivityはexported=falseです。外部アプリから直接呼び出さず、FusionCoreの公開SelectorActivity経由で起動します。"
            true -> warnings += "BootstrapActivityは公開されていますが、必要な内部起動引数の互換性は未確認です。直接呼び出しません。"
            null -> unknowns += "FusionCoreのBootstrapActivity公開状態を確認できません。"
        }
        if (!e.gameInstalled) blockers += "Android版Among Usがインストールされていません。"
        else if (!e.gameLauncherAvailable) blockers += "Among Usの起動Activityを確認できません。"

        if (e.androidApiLevel < FUSION_CORE_MIN_ANDROID_API) {
            blockers += "Android API " + e.androidApiLevel + " はFusionCoreの最小API " + FUSION_CORE_MIN_ANDROID_API + " 未満です。"
        } else if (e.androidApiLevel < FUSION_CORE_TESTED_ANDROID_API) {
            warnings += "Android API " + e.androidApiLevel + " は公開READMEにあるテスト済み範囲（API " + FUSION_CORE_TESTED_ANDROID_API + " 以上）より古く、動作保証がありません。"
        }

        if (REQUIRED_ABI !in e.deviceAbis) {
            blockers += "端末が " + REQUIRED_ABI + " に対応していません。確認した端末ABI：" + e.deviceAbis.joinToString().ifBlank { "不明" } + "。"
        }
        if (e.gameInstalled) {
            if (!e.gameApkScanComplete) {
                unknowns += e.gameApkScanNote ?: "Among Usのbase APK / split APKを最後まで読み取れず、IL2CPP ABIを確認できません。"
            } else if (REQUIRED_ABI !in e.gameIl2CppAbis) {
                blockers += "Among Us APK内に " + REQUIRED_ABI + "/libil2cpp.so がありません。検出ABI：" + e.gameIl2CppAbis.sorted().joinToString().ifBlank { "検出なし" } + "。"
            }
        }
        if (!e.storageRootConfigured) {
            warnings += "FusionCoreの保存先権限が未設定です。FusionCoreを一度開いてAmong Usを選択し、保存先フォルダーを作成してから指定してください。"
        }

        val level = when {
            blockers.isNotEmpty() -> FusionCoreLaunchPreflightLevel.BLOCKED
            unknowns.isNotEmpty() -> FusionCoreLaunchPreflightLevel.UNKNOWN
            warnings.isNotEmpty() -> FusionCoreLaunchPreflightLevel.CAUTION
            else -> FusionCoreLaunchPreflightLevel.READY
        }
        val candidate = blockers.isEmpty() && unknowns.isEmpty() &&
            e.fusionCoreInstalled && e.fusionCoreLauncherAvailable &&
            e.gameInstalled && e.gameLauncherAvailable &&
            e.androidApiLevel >= FUSION_CORE_MIN_ANDROID_API &&
            REQUIRED_ABI in e.deviceAbis && e.gameApkScanComplete &&
            REQUIRED_ABI in e.gameIl2CppAbis
        val headline = when (level) {
            FusionCoreLaunchPreflightLevel.READY -> "静的な起動条件を確認しました"
            FusionCoreLaunchPreflightLevel.CAUTION -> "基本条件を確認しました（注意事項あり）"
            FusionCoreLaunchPreflightLevel.UNKNOWN -> "APK情報が不足しているため判定保留です"
            FusionCoreLaunchPreflightLevel.BLOCKED -> "FusionCoreの起動条件を満たしていません"
        }
        val routeSummary = when (e.selectorActivityExported) {
            true -> "公開起動口：FusionCore SelectorActivity。ゲーム選択後のBootstrap処理はFusionCore内部で実行されます。" +
                if (e.bootstrapActivityExported == false) " BootstrapActivityは非公開（exported=false）のため、外部アプリから直接起動できません。"
                else " BootstrapActivityの外部直接起動は引数互換性が未検証のため使用しません。"
            false -> "FusionCoreの公開SelectorActivityを確認できず、安全な外部起動経路がありません。"
            null -> "FusionCoreの公開起動経路は未確認です。"
        }
        val details = "FusionCore公開Androidビルドの " + REQUIRED_ABI +
            " 条件と端末・Among Us APK内のIL2CPP構成を照合しました。検出したIL2CPP ABI：" +
            e.gameIl2CppAbis.sorted().joinToString().ifBlank { "不明" } + "。" +
            if (candidate) " 静的条件上はFusionCore経由の起動候補です。" else " この結果だけでは起動可否を確定できません。" + " " + routeSummary

        return FusionCoreLaunchPreflightReport(
            level = level,
            headline = headline,
            details = details,
            blockers = blockers + unknowns,
            warnings = warnings,
            detectedGameIl2CppAbis = e.gameIl2CppAbis.sorted(),
            canOpenFusionCore = e.fusionCoreInstalled && e.fusionCoreLauncherAvailable && e.selectorActivityExported == true,
            isGameLaunchCandidate = candidate && e.selectorActivityExported == true,
            launchRouteSummary = routeSummary,
            directBootstrapAvailable = e.bootstrapActivityExported == true
        )
    }
}
