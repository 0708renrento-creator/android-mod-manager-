package jp.androidmodmanager.data

import java.util.Locale

/**
 * Reads bounded source text and archive paths to find real Android-porting work.
 * Static inspection only: imported source is never compiled, loaded, or executed.
 */
data class SourcePortabilityReport(
    val isSuperNewRolesSource: Boolean,
    val projectTargets: List<String>,
    val androidCodeMarkers: List<String>,
    val androidAssetPaths: List<String>,
    val androidBridgePaths: List<String>,
    val externalGameReferenceMarkers: List<String>,
    val windowsCodeMarkers: List<String>,
    val sourceFileCount: Int,
    val notes: List<String>
)

object SourcePortabilityAnalyzer {
    fun inspect(
        entryPaths: Iterable<String>,
        sourceTexts: Map<String, String>
    ): SourcePortabilityReport {
        val paths = entryPaths.map { it.replace('\\', '/').trim('/') }
        val normalizedPaths = paths.map { it.lowercase(Locale.ROOT) }
        val sourceEntries = normalizedPaths.filter {
            it.endsWith(".cs") || it.endsWith(".csproj") ||
                it.endsWith(".props") || it.endsWith(".targets") || it.endsWith(".sln")
        }
        val allText = sourceTexts.entries.joinToString("\n") { (path, text) ->
            path.lowercase(Locale.ROOT) + "\n" + text.lowercase(Locale.ROOT)
        }

        fun markers(patterns: List<Pair<String, Regex>>): List<String> =
            patterns.filter { (_, regex) -> regex.containsMatchIn(allText) }
                .map { it.first }
                .take(MAX_MARKERS)

        val androidMarkers = markers(
            listOf(
                "ModHelpers.IsAndroid() / IsAndroid()" to Regex("""modhelpers\.isandroid\s*\(|\bisandroid\s*\("""),
                "RuntimePlatform.Android" to Regex("""runtimeplatform\.android"""),
                "AndroidJava / AndroidJNI" to Regex("""androidjava(object|class|proxy)?\b|androidjni\."""),
                "UnityPlayer.currentActivity / Android Activity" to Regex("""unityplayer\.currentactivity|android/app/activity"""),
                "TouchPhase / touchCount" to Regex("""touchphase\.began|input\.touchcount"""),
                "Application.persistentDataPath" to Regex("""application\.persistentdatapath"""),
                "Android-specific AssetBundle suffix" to Regex("""_android(\.bundle)?"""),
                "Android ABI native library reference" to Regex("""arm64-v8a|armeabi-v7a|android\.so"""),
                "Android-specific compile or runtime branch" to Regex("""#if\s+android|\bandroid\s*&&|\bandroid\s*\?""")
            )
        )
        val windowsMarkers = markers(
            listOf(
                "Windows bootstrapper / winhttp.dll" to Regex("""winhttp\.dll"""),
                "UnityDoorstop config" to Regex("""doorstop_config\.ini"""),
                "Windows registry API" to Regex("""microsoft\.win32|registrykey|winreg"""),
                "Windows process / executable launch" to Regex("""steam\.exe|among us\.exe|processstartinfo"""),
                "Windows native API / kernel32" to Regex("""kernel32|loadlibrary(w)?|getprocaddress"""),
                "BepInEx Windows plugin folder" to Regex("""bepinex[/\\]+plugins""")
            )
        )
        val projectTexts = sourceTexts.filterKeys {
            val name = it.substringAfterLast('/').lowercase(Locale.ROOT)
            name.endsWith(".csproj") || name.endsWith(".props") || name.endsWith(".targets")
        }.values
        val projectCombined = projectTexts.joinToString("\n")
        val targets = Regex("""(?is)<targetframeworks?>\s*([^<]+)\s*</targetframeworks?>""")
            .findAll(projectCombined)
            .map { it.groupValues[1].trim() }
            .distinct()
            .take(MAX_MARKERS)
            .toList()

        val androidAssets = paths.filter {
            val lower = it.lowercase(Locale.ROOT)
            lower.endsWith("_android.bundle") ||
                (lower.contains("/android/") && (lower.endsWith(".jar") || lower.endsWith(".java"))) ||
                (lower.contains("android") && lower.endsWith(".aar"))
        }.distinct().take(MAX_MARKERS)
        val bridgePaths = paths.filter {
            val lower = it.lowercase(Locale.ROOT)
            lower.endsWith(".java") && (lower.contains("/android/") || lower.contains("bridge"))
        }.distinct().take(MAX_MARKERS)

        val externalRefs = buildList {
            if (projectCombined.contains("$(AmongUs)/BepInEx/core", ignoreCase = true) ||
                projectCombined.contains("$(AmongUs)/BepInEx/interop", ignoreCase = true)
            ) add("$(AmongUs)/BepInEx/core or interop")
            if (projectCombined.contains("$(Build)/core", ignoreCase = true) ||
                projectCombined.contains("$(Build)/interop", ignoreCase = true)
            ) add("$(Build)/core or interop")
            if (projectCombined.contains("AmongUs.GameLibs.Android", ignoreCase = true)) {
                add("AmongUs.GameLibs.Android NuGet")
            }
            if (projectCombined.contains("BepInEx", ignoreCase = true) &&
                projectCombined.contains("interop", ignoreCase = true)
            ) add("BepInEx core / IL2CPP interop references")
        }.distinct().take(MAX_MARKERS)

        val hasSNRProject = normalizedPaths.any {
            it.substringAfterLast('/') == "supernewroles.csproj"
        }
        val hasSNRAndroidFiles = normalizedPaths.any {
            it.endsWith("/androidrightstickaim.cs") ||
                it.endsWith("/announcementimagerendererandroid.cs") ||
                it.endsWith("/android/presetfilepickerbridge/src/com/supernewroles/preset/presetfilepickerbridge.java") ||
                it.endsWith("/android/presetfilepickerbridge/build.ps1")
        }
        val hasSNRIdentity = allText.contains("namespace supernewroles") ||
            normalizedPaths.any { it.endsWith("/supernewroles/main.cs") }
        val isSnr = hasSNRProject && (hasSNRAndroidFiles || hasSNRIdentity)
        val hasStarlightSafetyValidation = allText.contains("starlight's android safety validation")

        val notes = buildList {
            if (isSnr) {
                add("SNRソースを検出しました。Android向けの入力処理・プラットフォーム分岐がソース内に存在します。")
                if (targets.any { it.contains("net6.0", ignoreCase = true) }) {
                    add("SNR本体プロジェクトは.NET 6.0を対象にしています。DLLのCPU形式だけでなく、Android版ゲームの参照アセンブリを合わせてビルドする必要があります。")
                }
                if (externalRefs.any { it.contains("$(Build)") || it.contains("$(AmongUs)") }) {
                    add("Among Us / BepInExの参照は外部の $(AmongUs) または $(Build) ディレクトリに依存しています。PC版参照をAndroid版へ置き換えるだけでなく、正しいAndroid IL2CPP interop一式が必要です。")
                }
                if (!externalRefs.any { it.contains("AmongUs.GameLibs.Android") }) {
                    add("プロジェクトファイル内にAmongUs.GameLibs.Androidの明示的なNuGet参照は見つかりませんでした。Android用参照が外部Build成果物から供給されるか、正規ビルド手順で確認してください。")
                }
                if (androidAssets.isNotEmpty()) {
                    add("Android専用AssetBundle / Java Bridgeが含まれています。PC用アセットをそのまま流用せず、Android版の同梱物を維持する必要があります。")
                }
                add("SNRのAndroidソースを検出したことは、今回のZIP自体がStarlight承認済みAndroid配布物であることを意味しません。")
                if (hasStarlightSafetyValidation) {
                    add("SNRのテストコードには、同一DLLがStarlightのAndroid安全性検査を通過する必要がある旨の記述があります。これはStarlight APIへの実行時依存やFusionCore互換性を証明しません。")
                }
                add("FusionCore向けの専用ビルド設定・実機検証記録は、このソース構成から確認できません。FusionCore側のBepInEx / IL2CPP参照に対する検証が別途必要です。")
            } else if (sourceEntries.isEmpty()) {
                add("C#ソースとプロジェクトファイルがありません。コンパイル済みPC DLLだけから、Android向けの入力・ファイルパス・Harmony処理を完全に移植することはできません。")
            } else if (androidMarkers.isEmpty() && windowsMarkers.isNotEmpty()) {
                add("Windows固有コードの痕跡があり、Android向け分岐を確認できません。ソース改修とAndroid版ゲーム参照での再ビルドが必要です。")
            } else if (androidMarkers.isNotEmpty()) {
                add("Android向けコード候補を検出しましたが、呼び出し経路やゲーム版の互換性までは静的検索だけでは証明できません。")
            } else {
                add("ソースファイルはありますが、Android向け実装の明確な目印を確認できませんでした。")
            }
            if (windowsMarkers.isNotEmpty() && androidMarkers.isNotEmpty()) {
                add("Windows専用処理とAndroid向け処理が同一ソースに存在します。プラットフォーム分岐の漏れをファイル単位で確認してください。")
            }
        }

        return SourcePortabilityReport(
            isSuperNewRolesSource = isSnr,
            projectTargets = targets,
            androidCodeMarkers = androidMarkers,
            androidAssetPaths = androidAssets,
            androidBridgePaths = bridgePaths,
            externalGameReferenceMarkers = externalRefs,
            windowsCodeMarkers = windowsMarkers,
            sourceFileCount = sourceEntries.size,
            notes = notes.take(MAX_NOTES)
        )
    }

    private const val MAX_MARKERS = 12
    private const val MAX_NOTES = 12
}
