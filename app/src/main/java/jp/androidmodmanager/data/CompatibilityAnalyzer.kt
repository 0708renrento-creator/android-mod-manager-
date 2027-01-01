package jp.androidmodmanager.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

enum class CompatibilityState { COMPATIBLE, INCOMPATIBLE, UNKNOWN }
enum class DiagnosticLevel { BLOCKING, UNKNOWN, WARNING }

data class CompatibilityIssue(
    val level: DiagnosticLevel,
    val title: String,
    val message: String,
    val evidence: String? = null
)

data class ProfileCompatibilityReport(
    val state: CompatibilityState,
    val moduleCount: Int,
    val dependencyCount: Int,
    val unresolvedDependencyCount: Int,
    val loaderDeclarations: List<String>,
    val issues: List<CompatibilityIssue>
)

/**
 * Conservative, metadata-only diagnostics. It never executes or modifies imported files.
 * A Compatible result means only that the inspected declarations did not show a conflict;
 * it is not a certification that a MOD will run in the game.
 */
object CompatibilityAnalyzer {
    private data class Dependency(val name: String, val version: String, val optional: Boolean)

    fun assessProfile(
        files: List<ImportedFile>,
        analyses: List<ModMetadata>,
        selectedFileIds: Set<String>,
        installedGameVersion: String?
    ): ProfileCompatibilityReport {
        val issues = mutableListOf<CompatibilityIssue>()
        val selected = files.filter { it.id in selectedFileIds }
        val candidates = selected.filter { it.fileType.uppercase(Locale.ROOT) in SUPPORTED_TYPES }
        val metadataById = analyses.associateBy { it.fileId }
        val moduleMetadata = candidates.mapNotNull { metadataById[it.id] }
        var dependencyCount = 0
        var unresolvedDependencyCount = 0

        if (selected.isEmpty()) {
            issues += CompatibilityIssue(
                DiagnosticLevel.UNKNOWN,
                "診断対象がありません",
                "プロファイルにファイルを登録してから診断してください。"
            )
        }
        if (candidates.isEmpty() && selected.isNotEmpty()) {
            issues += CompatibilityIssue(
                DiagnosticLevel.UNKNOWN,
                "解析対象形式がありません",
                "このプロファイルには対応するMOD形式のファイルがありません。"
            )
        }

        val unanalysed = candidates.filter { metadataById[it.id] == null }
        unanalysed.forEach { file ->
            issues += CompatibilityIssue(
                DiagnosticLevel.UNKNOWN,
                "未解析ファイル",
                "「${file.displayName}」はまだ解析されていません。",
                file.sha256
            )
        }

        candidates.forEach { file ->
            val metadata = metadataById[file.id] ?: return@forEach
            val format = metadata.detectedFormat.lowercase(Locale.ROOT)
            val hasWindowsDll = file.fileType.equals("DLL", true) ||
                format.contains("windows pe") ||
                metadata.detectedComponents.contains(".dll", ignoreCase = true)
            if (hasWindowsDll) {
                issues += CompatibilityIssue(
                    DiagnosticLevel.BLOCKING,
                    "Android非対応のWindowsバイナリ",
                    "「${file.displayName}」にWindows PE/DLLが含まれています。Android用ランタイム互換性は確認できないため、このプロファイルを適用可能とは判定しません。",
                    metadata.architecture ?: "Windows PE/DLL"
                )
            }

            if (installedGameVersion.isNullOrBlank()) {
                issues += CompatibilityIssue(
                    DiagnosticLevel.UNKNOWN,
                    "ゲームバージョン未確認",
                    "Among Usのインストール情報が取得できないため、対象バージョンとの照合ができません。"
                )
            } else if (metadata.gameVersion.isNullOrBlank()) {
                issues += CompatibilityIssue(
                    DiagnosticLevel.UNKNOWN,
                    "対象ゲーム版が不明",
                    "「${file.displayName}」の対象ゲームバージョンがマニフェストから読み取れません。"
                )
            } else {
                when (satisfiesVersion(installedGameVersion, metadata.gameVersion)) {
                    true -> Unit
                    false -> issues += CompatibilityIssue(
                        DiagnosticLevel.BLOCKING,
                        "ゲームバージョン不一致",
                        "「${file.displayName}」は ${metadata.gameVersion} 向けですが、端末のAmong Usは ${installedGameVersion} です。",
                        metadata.manifestPath
                    )
                    null -> issues += CompatibilityIssue(
                        DiagnosticLevel.UNKNOWN,
                        "ゲームバージョンの照合不可",
                        "「${file.displayName}」の対象ゲーム版の書式を照合できません。",
                        metadata.manifestPath
                    )
                }
            }
        }

        val loaders = moduleMetadata.mapNotNull { it.loader?.trim()?.takeIf(String::isNotBlank) }
            .distinctBy { normalizeName(it) }
        if (loaders.size > 1) {
            issues += CompatibilityIssue(
                DiagnosticLevel.BLOCKING,
                "ローダー宣言が競合",
                "同じプロファイル内で複数のローダーが宣言されています: ${loaders.joinToString(" / ")}"
            )
        }

        val identities = moduleMetadata.mapNotNull { metadata ->
            val identity = metadata.modId?.takeIf(String::isNotBlank) ?: metadata.modName?.takeIf(String::isNotBlank)
            identity?.let { normalizeName(it) to (metadata.modName ?: it) }
        }
        identities.groupBy { it.first }.filterValues { it.size > 1 }.forEach { (key, values) ->
            issues += CompatibilityIssue(
                DiagnosticLevel.BLOCKING,
                "MOD識別子の重複",
                "同じMOD識別子「${values.first().second}」が複数登録されています。",
                key
            )
        }

        val knownModules = moduleMetadata.mapNotNull { metadata ->
            val identity = metadata.modId?.takeIf(String::isNotBlank) ?: metadata.modName?.takeIf(String::isNotBlank)
            identity?.let { normalizeName(it) to metadata }
        }.groupBy({ it.first }, { it.second })

        moduleMetadata.forEach { metadata ->
            val dependencies = parseDependencies(metadata.dependenciesJson)
            if (dependencies == null) {
                issues += CompatibilityIssue(
                    DiagnosticLevel.UNKNOWN,
                    "依存情報を解析できません",
                    "「${metadata.modName ?: metadata.fileId}」の依存情報が不正な形式です。",
                    metadata.manifestPath
                )
                return@forEach
            }
            dependencyCount += dependencies.size
            dependencies.forEach { dependency ->
                val matches = knownModules[normalizeName(dependency.name)].orEmpty()
                if (matches.isEmpty()) {
                    if (!dependency.optional) {
                        unresolvedDependencyCount++
                        issues += CompatibilityIssue(
                            DiagnosticLevel.BLOCKING,
                            "必須依存MODが不足",
                            "「${metadata.modName ?: metadata.fileId}」には「${dependency.name}」が必要ですが、プロファイル内に見つかりません。",
                            dependency.version.ifBlank { null }
                        )
                    } else {
                        issues += CompatibilityIssue(
                            DiagnosticLevel.WARNING,
                            "任意依存MODが未登録",
                            "「${dependency.name}」は任意依存のため、未登録でもブロックしません。"
                        )
                    }
                } else if (matches.size > 1) {
                    unresolvedDependencyCount++
                    issues += CompatibilityIssue(
                        DiagnosticLevel.BLOCKING,
                        "依存MODが一意に決まりません",
                        "「${dependency.name}」に一致するファイルが複数あります。重複を解消してください。"
                    )
                } else {
                    val actualVersion = matches.single().version
                    val versionResult = satisfiesVersion(actualVersion, dependency.version)
                    when (versionResult) {
                        true -> Unit
                        false -> {
                            unresolvedDependencyCount++
                            issues += CompatibilityIssue(
                                DiagnosticLevel.BLOCKING,
                                "依存MODのバージョン不一致",
                                "「${dependency.name}」は ${dependency.version} が必要ですが、登録版は ${actualVersion ?: "不明"} です。"
                            )
                        }
                        null -> issues += CompatibilityIssue(
                            DiagnosticLevel.UNKNOWN,
                            "依存MODの版を照合できません",
                            "「${dependency.name}」のバージョン情報または制約形式が不足しています。"
                        )
                    }
                }
            }
        }

        val state = when {
            issues.any { it.level == DiagnosticLevel.BLOCKING } -> CompatibilityState.INCOMPATIBLE
            issues.any { it.level == DiagnosticLevel.UNKNOWN } -> CompatibilityState.UNKNOWN
            else -> CompatibilityState.COMPATIBLE
        }
        return ProfileCompatibilityReport(
            state = state,
            moduleCount = candidates.size,
            dependencyCount = dependencyCount,
            unresolvedDependencyCount = unresolvedDependencyCount,
            loaderDeclarations = loaders,
            issues = issues.distinct()
        )
    }

    private fun parseDependencies(raw: String): List<Dependency>? {
        if (raw.isBlank() || raw == "[]") return emptyList()
        return try {
            val array = JSONArray(raw)
            if (array.length() > MAX_DEPENDENCIES) return null
            buildList {
                for (index in 0 until array.length()) {
                    val value = array.opt(index)
                    val dependency = when (value) {
                        is JSONObject -> Dependency(
                            name = firstString(value, "name", "id", "modId", "dependency"),
                            version = firstString(value, "version", "range", "versionRange"),
                            optional = value.optBoolean("optional", false)
                        )
                        is String -> Dependency(value.trim(), "", false)
                        else -> null
                    }
                    if (dependency != null && dependency.name.isNotBlank()) add(dependency)
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun firstString(value: JSONObject, vararg keys: String): String {
        keys.forEach { key ->
            val candidate = value.optString(key).trim()
            if (candidate.isNotBlank() && candidate != "null") return candidate.take(150)
        }
        return ""
    }

    private fun satisfiesVersion(actual: String?, constraint: String): Boolean? {
        val expected = constraint.trim()
        if (expected.isBlank() || expected == "*") return true
        if (actual.isNullOrBlank()) return null
        val operators = listOf(">=", "<=", ">", "<", "=")
        val operator = operators.firstOrNull { expected.startsWith(it) }
        if (operator == null) return sameVersion(actual, expected)
        val target = expected.removePrefix(operator).trim()
        val comparison = compareNumericVersions(actual, target) ?: return null
        return when (operator) {
            ">=" -> comparison >= 0
            "<=" -> comparison <= 0
            ">" -> comparison > 0
            "<" -> comparison < 0
            else -> comparison == 0
        }
    }

    private fun compareNumericVersions(left: String, right: String): Int? {
        val numberPattern = Regex("\\d+")
        val a = numberPattern.findAll(left).mapNotNull { it.value.toLongOrNull() }.toList()
        val b = numberPattern.findAll(right).mapNotNull { it.value.toLongOrNull() }.toList()
        if (a.isEmpty() || b.isEmpty()) return null
        for (index in 0 until maxOf(a.size, b.size)) {
            val first = a.getOrElse(index) { 0L }
            val second = b.getOrElse(index) { 0L }
            if (first != second) return first.compareTo(second)
        }
        return 0
    }

    private fun sameVersion(left: String, right: String): Boolean {
        val normalizedLeft = left.trim().removePrefix("v").removePrefix("V")
        val normalizedRight = right.trim().removePrefix("v").removePrefix("V")
        return normalizedLeft.equals(normalizedRight, ignoreCase = true) ||
            compareNumericVersions(normalizedLeft, normalizedRight) == 0
    }

    private fun normalizeName(value: String): String =
        value.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)

    private const val MAX_DEPENDENCIES = 500
    private val SUPPORTED_TYPES = setOf("DLL", "ZIP", "APK", "JSON", "XML", "ARCHIVE")
}
