package jp.androidmodmanager.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Conservative pre-install checks for a FusionCore ZIP deployment.
 *
 * This is a static screening step only. Even a package with no detected blocker remains
 * UNKNOWN because PE/CLR headers and source markers cannot prove Android runtime compatibility.
 */
data class FusionCoreDeploymentPreflight(
    val state: CompatibilityState,
    val modName: String?,
    val modVersion: String?,
    val targetGameVersion: String?,
    val loader: String?,
    val issues: List<CompatibilityIssue>,
    val inspectedManagedModCount: Int = 0,
    val uninspectedManagedModCount: Int = 0,
    val untrackedExternalModCount: Int? = 0
) {
    val blocksInstallation: Boolean
        get() = state == CompatibilityState.INCOMPATIBLE

    fun blockingSummary(): String = issues
        .filter { it.level == DiagnosticLevel.BLOCKING }
        .joinToString("\n") { it.title + "：" + it.message }
}

object FusionCoreDeploymentAnalyzer {
    fun assess(
        file: ImportedFile,
        metadata: ModMetadata,
        installedGameVersion: String?,
        installedMods: List<FusionCoreModSnapshot> = emptyList(),
        uninspectedManagedModCount: Int = 0,
        untrackedExternalModCount: Int? = 0
    ): FusionCoreDeploymentPreflight {
        val issues = mutableListOf<CompatibilityIssue>()

        fun blocking(title: String, message: String, evidence: String? = null) {
            issues += CompatibilityIssue(DiagnosticLevel.BLOCKING, title, message, evidence)
        }
        fun unknown(title: String, message: String, evidence: String? = null) {
            issues += CompatibilityIssue(DiagnosticLevel.UNKNOWN, title, message, evidence)
        }
        fun warning(title: String, message: String, evidence: String? = null) {
            issues += CompatibilityIssue(DiagnosticLevel.WARNING, title, message, evidence)
        }

        val isAumod = file.fileType.equals("AUMOD", ignoreCase = true)
        if (!file.fileType.equals("ZIP", ignoreCase = true) && !isAumod) {
            blocking("対応パッケージ形式ではありません", "FusionCoreへのパッケージ導入にはZIPまたは検証済みAUMODが必要です。")
        }
        if (metadata.fileId != file.id) {
            blocking("解析対象が一致しません", "ファイルと解析結果のIDが一致しないため、導入を停止しました。")
        }
        val isExpectedPackageFormat = metadata.detectedFormat.equals("ZIP archive", ignoreCase = true) ||
            (isAumod && metadata.detectedFormat.equals("AUMOD Android MOD package", ignoreCase = true))
        if (!isExpectedPackageFormat) {
            unknown("パッケージ解析形式を確認できません", "解析結果がZIPまたはAUMODパッケージとして記録されていません。")
        }

        val components = metadata.detectedComponents.lineSequence()
            .map(String::trim)
            .filter(String::isNotBlank)
            .toList()

        if (isAumod && components.none { it.equals("AUMOD format: v1 verified", ignoreCase = true) }) {
            blocking(
                "AUMODの検証記録がありません",
                "AUMODマニフェストと全payloadのハッシュ検証を確認できないため、導入を停止しました。もう一度AUMODを解析してください。"
            )
        }

        val nativeDlls = components.filter { it.startsWith("Native PE DLL:", ignoreCase = true) }
        if (nativeDlls.isNotEmpty() || metadata.managedAssembly == false) {
            blocking(
                "WindowsネイティブDLLを検出",
                "ZIP内に管理対象.NETではないPE/DLLが含まれる可能性があります。Android向けのビルドを用意してください。",
                nativeDlls.take(8).joinToString("\n").ifBlank { metadata.architecture }
            )
        }

        val nativeLibraries = components.filter { it.startsWith("Native library:", ignoreCase = true) }
        if (nativeLibraries.isNotEmpty()) {
            blocking(
                "ネイティブ.soは現在の導入対象外",
                "このバージョンのFusionCore導入機能は.so依存ライブラリを配置・検証できません。対応するmanaged-only版を選んでください。",
                nativeLibraries.take(8).joinToString("\n")
            )
        }

        val windowsBootstrapMarkers = components.filter {
            it.startsWith("PC package marker:", ignoreCase = true) &&
                listOf(
                    "Windowsブートストラップ",
                    "UnityDoorstop",
                    "Windows向け.NETランタイム",
                    "Windows実行ファイル"
                ).any { marker -> it.contains(marker, ignoreCase = true) }
        }
        if (windowsBootstrapMarkers.isNotEmpty()) {
            blocking(
                "PC版起動構成を検出",
                "Windows向け起動ファイルまたはランタイム構成が含まれています。PC用パッケージはAndroidに導入できません。",
                windowsBootstrapMarkers.take(8).joinToString("\n")
            )
        }

        val hasManagedDll = components.any { it.startsWith("Managed DLL:", ignoreCase = true) }
        if (!hasManagedDll && metadata.managedAssembly != true && nativeDlls.isEmpty()) {
            unknown(
                "managed DLLの検出情報が不足",
                "ZIP解析でmanaged DLLを確認できませんでした。実際の導入時にも全DLLのPE/CLR検証を行い、未確認DLLは導入しません。"
            )
        }

        val gameTarget = metadata.gameVersion?.trim()?.takeIf(String::isNotBlank)
        val installed = installedGameVersion?.trim()?.takeIf(String::isNotBlank)
        when {
            installed == null -> unknown(
                "Among Usのゲーム版を照合できません",
                "端末にインストールされたAmong Usのバージョン情報が取得できないため、対象版を確認できません。"
            )
            gameTarget == null -> unknown(
                "対象ゲーム版が不明",
                "MODのマニフェストに対象ゲーム版がありません。作者の配布情報で対応版を確認してください。"
            )
            else -> when (CompatibilityAnalyzer.satisfiesVersion(installed, gameTarget)) {
                true -> Unit
                false -> blocking(
                    "Among Usのゲーム版が不一致",
                    "MODは " + gameTarget + " 向けですが、端末のAmong Usは " + installed + " です。",
                    metadata.manifestPath
                )
                null -> unknown(
                    "ゲーム版の書式を照合できません",
                    "対象版の表記を自動照合できません。作者の対応表を確認してください。",
                    metadata.manifestPath
                )
            }
        }

        val loader = metadata.loader?.trim()?.takeIf(String::isNotBlank)
        if (loader == null) {
            unknown("対象ローダーが不明", "マニフェストにローダー情報がありません。FusionCore/BepInEx向けであることを作者の説明で確認してください。")
        } else {
            val normalizedLoader = loader.lowercase(Locale.ROOT)
            when {
                normalizedLoader.contains("melonloader") ->
                    blocking("別ローダー向けMOD", "MelonLoader向けと宣言されています。FusionCore/BepInEx用パッケージではありません。", loader)
                normalizedLoader.contains("bepinex") || normalizedLoader.contains("fusioncore") -> Unit
                else -> unknown("ローダー互換性を確認できません", "宣言されたローダーがFusionCore/BepInEx向けか判断できません。", loader)
            }
        }

        val dependencyNames = readDependencies(metadata.dependenciesJson)
        if (dependencyNames == null) {
            unknown("依存情報を解析できません", "必須依存MODの宣言が読み取れません。作者の説明で必要なMODを確認してください。", metadata.manifestPath)
        } else {
            val installedIdentities = installedMods
                .flatMap { listOfNotNull(it.modId, it.modName) }
                .map { it.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit) }
                .toSet()
            val unresolvedRequired = dependencyNames.first.filter { dependency ->
                dependency.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit) !in installedIdentities
            }
            if (unresolvedRequired.isNotEmpty()) {
                unknown(
                    "必須依存MODの確認が必要",
                    "管理記録に一致する必須依存MODがありません。手動導入済みか、正しいバージョンがあるか確認してください。",
                    unresolvedRequired.joinToString("、")
                )
            }
        }
        if (dependencyNames != null && dependencyNames.second.isNotEmpty()) {
            warning(
                "任意依存MODがあります",
                "以下は任意依存です。必要な機能を使う場合のみ作者の案内に従ってください。",
                dependencyNames.second.joinToString("、")
            )
        }

        val androidEvidence = components.filter {
            it.startsWith("Android source adaptation:", ignoreCase = true) ||
                it.startsWith("Android asset:", ignoreCase = true) ||
                it.startsWith("Android Java bridge:", ignoreCase = true) ||
                it.startsWith("Android ABI library:", ignoreCase = true)
        }
        val pcPluginLayout = components.filter {
            it.contains("BepInEx/Pluginsディレクトリ構成", ignoreCase = true)
        }
        if (androidEvidence.isEmpty()) {
            unknown(
                "Android向け実装の証拠が見つかりません",
                "解析範囲内でAndroid専用コード・アセット・Java Bridgeを確認できませんでした。Android向けソースまたは公式対応表を確認してください。"
            )
        } else {
            warning(
                "Android向けの手掛かりを検出",
                "Android向けコードやアセットは移植の手掛かりですが、実際にAmong Us Androidで動作する証明ではありません。",
                androidEvidence.take(8).joinToString("\n")
            )
        }
        if (pcPluginLayout.isNotEmpty()) {
            warning(
                "BepInEx/Plugins構成を検出",
                "BepInExのフォルダー構成だけではAndroid対応を証明できません。対象ローダーとゲーム版を確認してください。"
            )
        }

        val assemblyFrameworks = components.filter {
            it.startsWith("Assembly target framework:", ignoreCase = true)
        }
        val assemblyReferences = components.filter {
            it.startsWith("Assembly reference:", ignoreCase = true)
        }
        val assemblyStringHints = components.filter {
            it.startsWith("Assembly target framework string evidence:", ignoreCase = true) ||
                it.startsWith("Assembly reference string evidence:", ignoreCase = true)
        }
        val hasParsedAssemblyMetadata = components.any {
            it.equals("Assembly metadata: ECMA-335 metadata parsed", ignoreCase = true)
        }
        if (assemblyFrameworks.isNotEmpty() || assemblyReferences.isNotEmpty() || assemblyStringHints.isNotEmpty()) {
            val detail = when {
                hasParsedAssemblyMetadata ->
                    "ECMA-335メタデータのTargetFrameworkAttribute / AssemblyRefテーブルから情報を読み取りました。参照名とバージョンは実データですが、FusionCore側の実装とのAPI・メソッド互換性までは照合していません。実行可能とは判定しません。"
                else ->
                    "DLL内に関連文字列が見つかりましたが、ECMA-335のAssemblyRefテーブルから読み取った参照ではありません。未検証の手掛かりとしてのみ扱います。実行可能とは判定しません。"
            }
            unknown(
                "DLL内部の実行環境情報を検出",
                detail,
                (assemblyFrameworks + assemblyReferences + assemblyStringHints).take(12).joinToString("\n")
            )
        }

        val snrEvidence = buildList {
            components.filter { it.contains("SuperNewRoles", ignoreCase = true) }.forEach { add(it) }
            metadata.warnings.lineSequence()
                .filter { it.contains("SNR", ignoreCase = true) || it.contains("Starlight", ignoreCase = true) }
                .take(8)
                .forEach { add(it) }
        }.distinct()
        val isSuperNewRolesCandidate =
            file.displayName.contains("SuperNewRoles", ignoreCase = true) ||
                metadata.modName.orEmpty().contains("SuperNewRoles", ignoreCase = true) ||
                metadata.modId.orEmpty().contains("SuperNewRoles", ignoreCase = true) ||
                snrEvidence.isNotEmpty()
        if (isSuperNewRolesCandidate) {
            unknown(
                "SNRのStarlightなし・FusionCore直接起動は未検証",
                "SNR公式Android導入案内はStarlight経由の導入・起動を指定しています。確認したSNRソースは.NET 6.0を対象とし、FusionCoreのBepInEx Unity IL2CPP側は.NET 10.0を対象にした独自forkです。ターゲットの違いだけで動作不可とは断定できませんが、BepInEx / IL2CPP Interop / HarmonyX / MonoModの参照・API互換性を確認し、FusionCore上での実機ロード試験が必要です。現段階ではStarlightなしで起動できるとは判定しません。",
                (snrEvidence + assemblyFrameworks + assemblyReferences).take(16).joinToString("\n")
                    .ifBlank { file.displayName }
            )
        }

        val coexistence = FusionCoreCoexistenceAnalyzer.inspect(
            incoming = FusionCoreModSnapshot.fromMetadata(metadata),
            installed = installedMods,
            uninspectedManagedModCount = uninspectedManagedModCount,
            untrackedExternalModCount = untrackedExternalModCount,
            installedGameVersion = installedGameVersion
        )
        issues += coexistence.issues

        // A clean static scan must never be presented as a runtime compatibility guarantee.
        unknown(
            "実機での動作・承認状態は未確認",
            "PE/CLRヘッダーやマニフェストだけでは、Android向けビルド・対象ゲームAPI・FusionCoreの対応・配布元の承認状態を証明できません。信頼できる作者のAndroid対応版だけを、バックアップ後に導入してください。"
        )

        val state = when {
            issues.any { it.level == DiagnosticLevel.BLOCKING } -> CompatibilityState.INCOMPATIBLE
            issues.any { it.level == DiagnosticLevel.UNKNOWN } -> CompatibilityState.UNKNOWN
            else -> CompatibilityState.COMPATIBLE
        }

        return FusionCoreDeploymentPreflight(
            state = state,
            modName = metadata.modName,
            modVersion = metadata.version,
            targetGameVersion = gameTarget,
            loader = loader,
            issues = issues.distinct(),
            inspectedManagedModCount = coexistence.inspectedManagedModCount,
            uninspectedManagedModCount = coexistence.uninspectedManagedModCount,
            untrackedExternalModCount = coexistence.untrackedExternalModCount
        )
    }

    private fun readDependencies(raw: String): Pair<List<String>, List<String>>? {
        if (raw.isBlank() || raw == "[]") return emptyList<String>() to emptyList()
        return runCatching {
            val array = JSONArray(raw)
            require(array.length() <= MAX_DEPENDENCIES)
            val required = linkedSetOf<String>()
            val optional = linkedSetOf<String>()
            for (index in 0 until array.length()) {
                when (val item = array.opt(index)) {
                    is JSONObject -> {
                        val name = firstString(item, "name", "id", "modId", "dependency")
                        if (name.isNotBlank()) {
                            if (item.optBoolean("optional", false)) optional += name else required += name
                        }
                    }
                    is String -> item.trim().takeIf(String::isNotBlank)?.let { required += it }
                }
            }
            required.toList() to optional.toList()
        }.getOrNull()
    }

    private fun firstString(value: JSONObject, vararg keys: String): String {
        keys.forEach { key ->
            val candidate = value.optString(key).trim()
            if (candidate.isNotBlank() && candidate != "null") return candidate.take(150)
        }
        return ""
    }

    private const val MAX_DEPENDENCIES = 500
}