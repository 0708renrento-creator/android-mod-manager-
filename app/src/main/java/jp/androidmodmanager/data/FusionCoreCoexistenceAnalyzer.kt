package jp.androidmodmanager.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class FusionCoreModSnapshot(
    val modId: String? = null,
    val modName: String? = null,
    val version: String? = null,
    val gameVersion: String? = null,
    val loader: String? = null,
    val dependenciesJson: String = "[]",
    val conflicts: List<String> = emptyList(),
    val dllNames: List<String> = emptyList()
) {
    companion object {
        fun fromMetadata(metadata: ModMetadata, fallbackDllNames: List<String> = emptyList()): FusionCoreModSnapshot {
            val lines = metadata.detectedComponents.lineSequence().map(String::trim).toList()
            val conflicts = lines
                .filter { it.startsWith("Declared conflict:", ignoreCase = true) }
                .map { it.substringAfter(':').trim() }
                .filter(String::isNotBlank)
                .distinctBy(::normalizeIdentity)
                .take(200)
            val detectedDlls = lines
                .filter {
                    it.startsWith("Managed DLL:", ignoreCase = true) ||
                        it.startsWith("AUMOD entrypoint:", ignoreCase = true) ||
                        it.startsWith("AUMOD managed-library:", ignoreCase = true)
                }
                .map { it.substringAfter(':').trim().substringAfterLast('/') }
                .filter { it.endsWith(".dll", ignoreCase = true) }
            val names = (detectedDlls + fallbackDllNames.map { it.substringAfterLast('/') })
                .filter { it.endsWith(".dll", ignoreCase = true) }
                .distinctBy { it.lowercase(Locale.ROOT) }
                .take(100)
            return FusionCoreModSnapshot(
                modId = metadata.modId?.trim()?.takeIf(String::isNotBlank),
                modName = metadata.modName?.trim()?.takeIf(String::isNotBlank),
                version = metadata.version?.trim()?.takeIf(String::isNotBlank),
                gameVersion = metadata.gameVersion?.trim()?.takeIf(String::isNotBlank),
                loader = metadata.loader?.trim()?.takeIf(String::isNotBlank),
                dependenciesJson = metadata.dependenciesJson.takeIf { it.length <= MAX_DEPENDENCIES_JSON } ?: "[]",
                conflicts = conflicts,
                dllNames = names
            )
        }

        private fun normalizeIdentity(value: String): String =
            value.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)

        private const val MAX_DEPENDENCIES_JSON = 64 * 1024
    }
}

data class FusionCoreCoexistenceResult(
    val issues: List<CompatibilityIssue>,
    val inspectedManagedModCount: Int,
    val uninspectedManagedModCount: Int,
    val untrackedExternalModCount: Int?
)

object FusionCoreCoexistenceAnalyzer {
    private data class Dependency(val name: String, val version: String, val optional: Boolean)

    fun inspect(
        incoming: FusionCoreModSnapshot,
        installed: List<FusionCoreModSnapshot>,
        uninspectedManagedModCount: Int = 0,
        untrackedExternalModCount: Int? = 0,
        installedGameVersion: String? = null
    ): FusionCoreCoexistenceResult {
        val issues = mutableListOf<CompatibilityIssue>()
        val incomingAliases = aliases(incoming)

        if (incoming.modId.isNullOrBlank()) {
            issues += CompatibilityIssue(
                DiagnosticLevel.UNKNOWN,
                "MOD IDを確認できません",
                "マニフェストからMOD IDを読み取れないため、ローダー内部のGUID重複までは自動判定できません。"
            )
        }

        installed.forEach { existing ->
            val existingAliases = aliases(existing)
            val incomingId = normalize(incoming.modId)
            val existingId = normalize(existing.modId)

            if (incomingId.isNotBlank() && incomingId == existingId) {
                issues += CompatibilityIssue(
                    DiagnosticLevel.BLOCKING,
                    "同じMOD IDがすでに導入されています",
                    "「${incoming.modName ?: incoming.modId}」と同じMOD IDを持つMODが導入済みです。別バージョンを同時に重ねず、更新として扱ってください。",
                    incoming.modId
                )
            }

            val declaredByIncoming = incoming.conflicts.firstOrNull { normalize(it) in existingAliases }
            val declaredByExisting = existing.conflicts.firstOrNull { normalize(it) in incomingAliases }
            if (declaredByIncoming != null || declaredByExisting != null) {
                val evidence = buildList {
                    if (declaredByIncoming != null) add("新しいMODの競合宣言: $declaredByIncoming")
                    if (declaredByExisting != null) add("導入済みMODの競合宣言: $declaredByExisting")
                }.joinToString("\n")
                issues += CompatibilityIssue(
                    DiagnosticLevel.BLOCKING,
                    "MOD同士の明示的な競合を検出",
                    "「${incoming.modName ?: incoming.modId ?: "新しいMOD"}」と「${existing.modName ?: existing.modId ?: "導入済みMOD"}」は同時利用できないと宣言されています。",
                    evidence
                )
            }

            val incomingName = normalize(incoming.modName)
            val existingName = normalize(existing.modName)
            if (incomingName.isNotBlank() && incomingName == existingName &&
                incomingId.isNotBlank() && existingId.isNotBlank() && incomingId != existingId
            ) {
                issues += CompatibilityIssue(
                    DiagnosticLevel.WARNING,
                    "MOD名が重複しています",
                    "名前が同じでMOD IDは異なります。別MODの可能性もあるため導入は止めませんが、配布元を確認してください。",
                    incoming.modName
                )
            }

            val loaderA = loaderFamily(incoming.loader)
            val loaderB = loaderFamily(existing.loader)
            if (loaderA != null && loaderB != null && loaderA != loaderB) {
                issues += CompatibilityIssue(
                    DiagnosticLevel.BLOCKING,
                    "ローダーの組み合わせが競合",
                    "新しいMODは「${incoming.loader}」、導入済みMODは「${existing.loader}」向けです。同じFusionCore/BepInEx環境で使えない組み合わせのため停止しました。"
                )
            }

            val sameDllNames = incoming.dllNames.map(::normalizeFileName).toSet()
                .intersect(existing.dllNames.map(::normalizeFileName).toSet())
                .filter(String::isNotBlank)
            if (sameDllNames.isNotEmpty()) {
                issues += CompatibilityIssue(
                    DiagnosticLevel.WARNING,
                    "同名DLLを検出",
                    "別々のMODに同じDLL名が含まれています。共通ライブラリの場合もありますが、アセンブリの読み込み先が競合する可能性があるため確認してください。",
                    sameDllNames.take(8).joinToString("、")
                )
            }

            val oldGame = existing.gameVersion?.takeIf(String::isNotBlank)
            if (!installedGameVersion.isNullOrBlank() && oldGame != null &&
                CompatibilityAnalyzer.satisfiesVersion(installedGameVersion, oldGame) == false
            ) {
                issues += CompatibilityIssue(
                    DiagnosticLevel.WARNING,
                    "導入済みMODの対象ゲーム版が古い可能性",
                    "「${existing.modName ?: existing.modId ?: "導入済みMOD"}」は $oldGame 向けです。現在のゲーム版 $installedGameVersion との互換性を確認してください。"
                )
            }
        }

        checkDependencies(incoming, installed, issues)
        installed.forEach { existing ->
            val dependencies = parseDependencies(existing.dependenciesJson) ?: return@forEach
            dependencies.filterNot { it.optional }.forEach { dependency ->
                if (normalize(dependency.name) in incomingAliases) {
                    checkDependencyVersion(
                        sourceName = existing.modName ?: existing.modId ?: "導入済みMOD",
                        dependency = dependency,
                        target = incoming,
                        issues = issues
                    )
                }
            }
        }

        if (uninspectedManagedModCount > 0) {
            issues += CompatibilityIssue(
                DiagnosticLevel.UNKNOWN,
                "一部の導入済みMODは自動照合できません",
                "旧バージョンで導入したMODまたはMOD IDのない導入記録が ${uninspectedManagedModCount}件あります。既存MODの説明と対応版を確認してください。"
            )
        }
        if (untrackedExternalModCount == null) {
            issues += CompatibilityIssue(
                DiagnosticLevel.UNKNOWN,
                "外部MODを確認できません",
                "FusionCoreのpluginsフォルダーを完全に読み取れなかったため、手動導入MODの有無を判定できません。保存先の読み取り権限を確認してください。"
            )
        } else if (untrackedExternalModCount > 0) {
            issues += CompatibilityIssue(
                DiagnosticLevel.UNKNOWN,
                "手動導入MODは自動照合できません",
                "このアプリ以外から導入されたMODが " + untrackedExternalModCount + "件あります。管理記録がないため、競合・依存関係を確認できません。"
            )
        }

        return FusionCoreCoexistenceResult(
            issues = issues.distinct(),
            inspectedManagedModCount = installed.size,
            uninspectedManagedModCount = uninspectedManagedModCount,
            untrackedExternalModCount = untrackedExternalModCount
        )
    }

    private fun checkDependencies(
        owner: FusionCoreModSnapshot,
        installed: List<FusionCoreModSnapshot>,
        issues: MutableList<CompatibilityIssue>
    ) {
        val dependencies = parseDependencies(owner.dependenciesJson)
        if (dependencies == null) {
            issues += CompatibilityIssue(
                DiagnosticLevel.UNKNOWN,
                "新しいMODの依存情報を解析できません",
                "依存宣言の書式を確認できません。作者の説明に従って必要なMODを確認してください。"
            )
            return
        }
        dependencies.forEach { dependency ->
            val identity = normalize(dependency.name)
            val matches = installed.filter { identity in aliases(it) }
            when {
                matches.isEmpty() && !dependency.optional -> issues += CompatibilityIssue(
                    DiagnosticLevel.UNKNOWN,
                    "必須依存MODの確認が必要",
                    "「${dependency.name}」が管理対象MOD一覧に見つかりません。手動導入済みの可能性もあるため、存在とバージョンを確認してください。"
                )
                matches.size > 1 -> issues += CompatibilityIssue(
                    if (dependency.optional) DiagnosticLevel.WARNING else DiagnosticLevel.UNKNOWN,
                    "依存MODの候補が複数あります",
                    "「${dependency.name}」に一致する導入済みMODが複数あります。正しい依存先を確認してください。"
                )
                matches.size == 1 -> checkDependencyVersion(
                    sourceName = owner.modName ?: owner.modId ?: "新しいMOD",
                    dependency = dependency,
                    target = matches.single(),
                    issues = issues
                )
            }
        }
    }

    private fun checkDependencyVersion(
        sourceName: String,
        dependency: Dependency,
        target: FusionCoreModSnapshot,
        issues: MutableList<CompatibilityIssue>
    ) {
        when (CompatibilityAnalyzer.satisfiesVersion(target.version, dependency.version)) {
            true -> Unit
            false -> issues += CompatibilityIssue(
                if (dependency.optional) DiagnosticLevel.WARNING else DiagnosticLevel.BLOCKING,
                if (dependency.optional) "任意依存MODのバージョンが不一致" else "必須依存MODのバージョンが競合",
                "「$sourceName」は「${dependency.name}」の ${dependency.version} を要求しますが、導入済み版は ${target.version ?: "不明"} です。" +
                    if (dependency.optional) " 任意依存のため導入は停止しません。" else ""
            )
            null -> issues += CompatibilityIssue(
                if (dependency.optional) DiagnosticLevel.WARNING else DiagnosticLevel.UNKNOWN,
                if (dependency.optional) "任意依存MODのバージョンを照合できません" else "依存MODのバージョンを照合できません",
                "「${dependency.name}」のバージョン情報または制約形式が不足しています。" +
                    if (dependency.optional) " 任意依存のため導入は停止しません。" else ""
            )
        }
    }

    private fun parseDependencies(raw: String): List<Dependency>? {
        if (raw.isBlank() || raw == "[]") return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            require(array.length() <= MAX_DEPENDENCIES)
            buildList {
                for (index in 0 until array.length()) {
                    when (val item = array.opt(index)) {
                        is JSONObject -> {
                            val name = firstString(item, "name", "id", "modId", "dependency")
                            if (name.isNotBlank()) {
                                add(
                                    Dependency(
                                        name = name,
                                        version = firstString(item, "version", "range", "versionRange"),
                                        optional = item.optBoolean("optional", false)
                                    )
                                )
                            }
                        }
                        is String -> item.trim().takeIf(String::isNotBlank)?.let {
                            add(Dependency(it, "", false))
                        }
                    }
                }
            }
        }.getOrNull()
    }

    private fun firstString(value: JSONObject, vararg keys: String): String {
        keys.forEach { key ->
            val candidate = value.optString(key).trim()
            if (candidate.isNotBlank() && candidate != "null") return candidate.take(150)
        }
        return ""
    }

    private fun aliases(snapshot: FusionCoreModSnapshot): Set<String> =
        setOfNotNull(snapshot.modId, snapshot.modName)
            .map(::normalize)
            .filter(String::isNotBlank)
            .toSet()

    private fun loaderFamily(raw: String?): String? {
        val value = normalize(raw)
        if (value.isBlank()) return null
        return when {
            "bepinex" in value || "fusioncore" in value -> "bepinex-fusion"
            "melonloader" in value -> "melonloader"
            else -> value
        }
    }

    private fun normalize(value: String?): String =
        value.orEmpty().lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)

    private fun normalizeFileName(value: String): String =
        value.substringAfterLast('/').lowercase(Locale.ROOT)

    private const val MAX_DEPENDENCIES = 500
}