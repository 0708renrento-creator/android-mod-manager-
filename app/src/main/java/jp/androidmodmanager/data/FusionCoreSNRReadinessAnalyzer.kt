package jp.androidmodmanager.data

import java.util.Locale

/**
 * Static evidence summary for the specific SuperNewRoles -> FusionCore path.
 * This never claims that a plugin has loaded or that a match is safe for gameplay.
 */
data class FusionCoreSNRReadinessReport(
    val status: String,
    val details: String,
    val pluginFiles: List<String>,
    val targetFrameworkMonikers: List<String>,
    val pinvokeMethodCount: Int?,
    val missingRuntimeAssemblies: List<String>,
    val dependencyFindingCount: Int,
    val apiFindingCount: Int,
    val uninspectedFileCount: Int,
    val staticChecksPassed: Boolean,
    val notes: List<String>
)

object FusionCoreSNRReadinessAnalyzer {
    private val requiredRuntimeAssemblyGroups = listOf(
        listOf("BepInEx.Unity.IL2CPP"),
        listOf("BepInEx.Core"),
        listOf("0Harmony", "HarmonyX"),
        listOf("Il2CppInterop.Runtime")
    )

    fun analyze(
        runtimeAssemblies: List<FusionCoreAssemblyIdentity>,
        pluginAssemblies: List<FusionCorePluginAssembly>,
        dependencyFindings: List<FusionCoreAssemblyDependencyFinding>,
        apiFindings: List<FusionCoreApiFinding>,
        uninspectedFiles: List<String>,
        scanTruncated: Boolean
    ): FusionCoreSNRReadinessReport? {
        val snrPlugins = pluginAssemblies.filter(::isSuperNewRoles)
        if (snrPlugins.isEmpty()) return null

        fun normalize(value: String): String =
            value.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)

        val availableRuntimeNames = runtimeAssemblies.map { normalize(it.name) }.toSet()
        val missingRuntime = requiredRuntimeAssemblyGroups
            .filter { aliases -> aliases.none { normalize(it) in availableRuntimeNames } }
            .map { aliases -> aliases.joinToString(" / ") }

        val snrPaths = snrPlugins.map { it.relativePath }.toSet()
        val snrDependencyFindings = dependencyFindings.filter { it.pluginFile in snrPaths }
        val snrApiFindings = apiFindings.filter { it.pluginFile in snrPaths }
        val frameworks = snrPlugins.flatMap { it.targetFrameworkMonikers }
            .distinct().take(MAX_FRAMEWORKS)
        val pinvokeCounts = snrPlugins.map { it.pinvokeMethodCount }
        val pinvokeCount = if (pinvokeCounts.all { it != null }) {
            pinvokeCounts.filterNotNull().sum()
        } else {
            null
        }
        val metadataComplete = snrPlugins.all {
            it.metadataParsed && it.apiSurfaceComplete && it.pinvokeMethodCount != null
        } && !scanTruncated && uninspectedFiles.isEmpty()
        val allParsed = snrPlugins.all { it.metadataParsed }
        val staticChecksPassed = allParsed &&
            pinvokeCount == 0 &&
            missingRuntime.isEmpty() &&
            snrDependencyFindings.isEmpty() &&
            snrApiFindings.isEmpty() &&
            metadataComplete

        val status = when {
            !allParsed -> "SNRを検出しましたが、Assemblyメタデータが未解析です"
            pinvokeCount != null && pinvokeCount > 0 ->
                "Android向け安全性の確認候補があります（P/Invoke検出）"
            missingRuntime.isNotEmpty() ->
                "FusionCoreの必須ローダー構成を確認できません"
            snrApiFindings.any { it.type == FusionCoreApiFindingType.MEMBER_SIGNATURE_UNKNOWN } ->
                "FusionCoreのAPI署名を一部解析できず、互換性は未判定です"
            snrApiFindings.isNotEmpty() ->
                "FusionCoreのAPI照合で不一致候補があります"
            snrDependencyFindings.isNotEmpty() ->
                "FusionCoreの依存Assemblyに確認候補があります"
            !metadataComplete ->
                "静的照合は一部不明です"
            else ->
                "静的なSNR / FusionCore照合を通過しました"
        }

        val details = buildString {
            append("SNR DLL ")
            append(snrPlugins.size)
            append("件。対象Framework: ")
            append(frameworks.joinToString(" / ").ifBlank { "不明" })
            append("。P/Invokeメソッド: ")
            append(pinvokeCount?.toString() ?: "未判定")
            append("。ローダーAssembly未検出候補: ")
            append(missingRuntime.size)
            append("件。依存確認候補: ")
            append(snrDependencyFindings.size)
            append("件。API確認候補: ")
            append(snrApiFindings.size)
            append("件。")
        }

        val notes = buildList {
            if (frameworks.any { it.contains("Version=v6.0", ignoreCase = true) }) {
                add("SNRの対象は.NET 6.0です。FusionCoreの公開READMEは.NET 10.0の実行環境を記載していますが、TFMの世代差だけで起動可否は決まりません。")
            } else if (frameworks.isEmpty()) {
                add("対象Frameworkを読み取れませんでした。")
            }
            if (pinvokeCount == 0) {
                add("P/Invokeメソッドは検出されませんでした。これはSNRソース側のAndroid安全性テストの一条件と一致しますが、完全な安全性検査ではありません。")
            } else if (pinvokeCount == null) {
                add("P/Invoke属性を完全に調べられていません。未検出と0件は区別しています。")
            } else {
                add("P/Invokeメソッドが検出されました。Android上での利用可否を個別に調べる必要があります。")
            }
            if (missingRuntime.isNotEmpty()) {
                add("必要なAssemblyが選択フォルダーのBepInEx/core・interop内で見つかりません。別の配置場所や未走査領域の可能性もあるため、欠落確定ではありません。")
            }
            if (snrDependencyFindings.isNotEmpty()) {
                add("SNR自身のAssemblyRefに未検出・バージョン差・重複版の候補があります。")
            }
            if (snrApiFindings.any { it.type == FusionCoreApiFindingType.MEMBER_SIGNATURE_UNKNOWN }) {
                add("SNRが参照するCLRメンバー署名の一部をデコードできず、互換性を確定できていません。未照合を一致として扱っていません。")
            } else if (snrApiFindings.isNotEmpty()) {
                add("SNRが参照する型・メソッド・フィールドの署名に確認候補があります。詳細は通常のAPI診断欄に表示されます。")
            }
            if (!metadataComplete) {
                add("解析上限・読み取り不能ファイル・メタデータ不足が残っており、静的な一致を確定できません。")
            }
            add("FusionCoreは独自のBepInEx FusionとCoreCLR実行環境を使用します。SNRの現行ソースにAndroid向け分岐があっても、そのDLLがFusionCore向け参照でビルドされたことや、実際にロードされることは証明されません。")
            if (staticChecksPassed) {
                add("今回の検査範囲では大きな静的差分は見つかりませんでした。実機起動・ゲーム内機能テストまでは未確認です。")
            }
        }.take(MAX_NOTES)

        return FusionCoreSNRReadinessReport(
            status = status,
            details = details,
            pluginFiles = snrPlugins.map { it.relativePath }.take(MAX_PLUGIN_FILES),
            targetFrameworkMonikers = frameworks,
            pinvokeMethodCount = pinvokeCount,
            missingRuntimeAssemblies = missingRuntime,
            dependencyFindingCount = snrDependencyFindings.size,
            apiFindingCount = snrApiFindings.size,
            uninspectedFileCount = uninspectedFiles.size,
            staticChecksPassed = staticChecksPassed,
            notes = notes
        )
    }

    private fun isSuperNewRoles(plugin: FusionCorePluginAssembly): Boolean {
        val assemblyName = plugin.assemblyName.orEmpty()
        val fileName = plugin.fileName
        return assemblyName.equals("SuperNewRoles", ignoreCase = true) ||
            fileName.equals("SuperNewRoles.dll", ignoreCase = true)
    }

    private const val MAX_FRAMEWORKS = 6
    private const val MAX_PLUGIN_FILES = 8
    private const val MAX_NOTES = 10
}
