package jp.androidmodmanager.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.ArrayDeque
import java.util.Locale

enum class CompatibilityState { COMPATIBLE, INCOMPATIBLE, UNKNOWN }
enum class DiagnosticLevel { BLOCKING, UNKNOWN, WARNING }

data class CompatibilityIssue(
    val level: DiagnosticLevel,
    val title: String,
    val message: String,
    val evidence: String? = null
)

data class DependencyProfileSuggestion(
    val fileId: String,
    val fileName: String,
    val modName: String,
    val version: String?,
    val requiredBy: String
)

data class ProfileCompatibilityReport(
    val state: CompatibilityState,
    val moduleCount: Int,
    val dependencyCount: Int,
    val unresolvedDependencyCount: Int,
    val loaderDeclarations: List<String>,
    val issues: List<CompatibilityIssue>,
    val dependencySuggestions: List<DependencyProfileSuggestion> = emptyList(),
    val dependencyGraph: DependencyGraph = DependencyGraph()
)

/**
 * Conservative, metadata-only diagnostics. It never executes or modifies imported files.
 * Suggested dependency files are already imported locally and are only added to a manager
 * profile after the user confirms. A clean result is not a runtime compatibility guarantee.
 */
object CompatibilityAnalyzer {
    private data class Dependency(val name: String, val version: String, val optional: Boolean)
    private data class ModuleRecord(val file: ImportedFile, val metadata: ModMetadata)
    private data class ParsedVersion(val numbers: List<Long>, val prerelease: List<String>?)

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
        val libraryModules = files
            .filter { it.fileType.uppercase(Locale.ROOT) in DEPENDENCY_TYPES }
            .mapNotNull { file -> metadataById[file.id]?.let { ModuleRecord(file, it) } }
            .filterNot { record ->
                val isVerifiedAumod =
                    record.file.fileType.equals("AUMOD", ignoreCase = true) &&
                        record.metadata.detectedFormat.equals("AUMOD Android MOD package", ignoreCase = true) &&
                        record.metadata.loader.equals("BepInEx Fusion", ignoreCase = true) &&
                        record.metadata.detectedComponents.lineSequence().any {
                            it.trim().equals("AUMOD format: v1 verified", ignoreCase = true)
                        }
                !isVerifiedAumod && (
                    record.file.fileType.equals("DLL", true) ||
                        record.metadata.detectedFormat.contains("windows pe", ignoreCase = true) ||
                        record.metadata.detectedComponents.contains(".dll", ignoreCase = true)
                    )
            }
        val libraryByIdentity = libraryModules
            .flatMap { record -> record.metadata.identityAliases().map { identity -> identity to record } }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, records) -> records.distinctBy { it.file.id } }

        var dependencyCount = 0
        var unresolvedDependencyCount = 0
        val suggestions = linkedMapOf<String, DependencyProfileSuggestion>()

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

        candidates.filter { metadataById[it.id] == null }.forEach { file ->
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
            val hasDllContent = file.fileType.equals("DLL", true) ||
                format.contains("windows pe") ||
                metadata.detectedComponents.contains(".dll", ignoreCase = true)
            val hasNativeWindowsBinary = metadata.managedAssembly == false ||
                metadata.detectedComponents.contains("Native PE DLL:", ignoreCase = true)
            val hasManagedAssembly = metadata.managedAssembly == true ||
                metadata.detectedComponents.contains("Managed DLL:", ignoreCase = true)

            if (hasDllContent && hasNativeWindowsBinary) {
                issues += CompatibilityIssue(
                    DiagnosticLevel.BLOCKING,
                    "WindowsネイティブDLLはAndroid非対応",
                    "「" + file.displayName + "」にWindows向けネイティブPE/DLLが含まれています。Android版Among Usでは使用できません。",
                    metadata.architecture ?: "Windows native PE"
                )
            } else if (hasDllContent && hasManagedAssembly) {
                issues += CompatibilityIssue(
                    DiagnosticLevel.UNKNOWN,
                    "Android向けMODビルドの確認が必要",
                    "「" + file.displayName + "」は.NET DLLとして検出されました。AnyCPU形式だけではAndroid対応を証明できません。Among Us Android用アセンブリ・Android向け実装・Starlight側の承認状態を確認するまで、動作可能とは判定しません。",
                    metadata.architecture ?: "Managed .NET assembly"
                )
            } else if (hasDllContent) {
                issues += CompatibilityIssue(
                    DiagnosticLevel.UNKNOWN,
                    "DLLの実行互換性を確認できません",
                    "「" + file.displayName + "」のDLL種別を確定できません。PC用DLLまたはAndroid非対応の可能性があるため、動作可能とは判定しません。",
                    metadata.architecture ?: "Unknown DLL format"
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

        val duplicateIdentityGroups = linkedMapOf<String, Pair<String, List<ModMetadata>>>()
        moduleMetadata
            .groupBy { metadata ->
                val stableId = metadata.modId?.takeIf(String::isNotBlank)?.let(::normalizeName)
                val fallbackName = metadata.modName?.takeIf(String::isNotBlank)?.let(::normalizeName)
                when {
                    !stableId.isNullOrBlank() -> "id:$stableId"
                    !fallbackName.isNullOrBlank() -> "name:$fallbackName"
                    else -> ""
                }
            }
            .filterKeys(String::isNotBlank)
            .forEach { (identityKey, matches) ->
                val uniqueMatches = matches.distinctBy { it.fileId }
                if (uniqueMatches.size > 1) {
                    val groupKey = uniqueMatches.map { it.fileId }.sorted().joinToString("|")
                    val evidence = if (identityKey.startsWith("id:")) {
                        uniqueMatches.first().modId.orEmpty()
                    } else {
                        uniqueMatches.first().modName.orEmpty()
                    }
                    duplicateIdentityGroups.putIfAbsent(groupKey, evidence to uniqueMatches)
                }
            }
        duplicateIdentityGroups.values.forEach { (alias, matches) ->
            issues += CompatibilityIssue(
                DiagnosticLevel.BLOCKING,
                "MOD識別子の重複",
                "「${matches.first().modName ?: alias}」に一致するMODが複数登録されています。",
                alias
            )
        }

        val identityAliasesByFileId = moduleMetadata.associate { metadata ->
            metadata.fileId to metadata.identityAliases()
        }
        moduleMetadata.forEach { source ->
            val sourceName = source.modName?.takeIf(String::isNotBlank)
                ?: moduleIdentity(source)
                ?: source.fileId
            source.detectedComponents.lineSequence()
                .map(String::trim)
                .filter { it.startsWith(DECLARED_CONFLICT_PREFIX) }
                .map { it.removePrefix(DECLARED_CONFLICT_PREFIX).trim() }
                .filter(String::isNotBlank)
                .distinctBy(::normalizeName)
                .forEach { declaredConflict ->
                    val conflictIdentity = normalizeName(declaredConflict)
                    if (conflictIdentity.isNotBlank()) {
                        moduleMetadata
                            .filter { other ->
                                other.fileId != source.fileId &&
                                    conflictIdentity in identityAliasesByFileId[other.fileId].orEmpty()
                            }
                            .forEach { other ->
                                val otherName = other.modName?.takeIf(String::isNotBlank)
                                    ?: moduleIdentity(other)
                                    ?: other.fileId
                                issues += CompatibilityIssue(
                                    DiagnosticLevel.BLOCKING,
                                    "MOD同士の競合宣言",
                                    "「" + sourceName + "」は「" + otherName + "」と同時利用できないとマニフェストで宣言しています。",
                                    declaredConflict
                                )
                            }
                    }
                }
        }

        val selectedByIdentity = moduleMetadata
            .flatMap { metadata -> metadata.identityAliases().map { identity -> identity to metadata } }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, records) -> records.distinctBy { it.fileId } }

        // Expand the local dependency graph without downloading or executing anything.
        // Each file is visited at most once, so circular dependencies cannot loop forever.
        val pending = ArrayDeque<ModMetadata>()
        moduleMetadata.forEach { pending.addLast(it) }
        val visitedFileIds = mutableSetOf<String>()
        while (pending.isNotEmpty()) {
            val parent = pending.removeFirst()
            if (!visitedFileIds.add(parent.fileId)) continue
            val parentName = parent.modName?.takeIf(String::isNotBlank) ?: parent.fileId
            val dependencies = parseDependencies(parent.dependenciesJson)
            if (dependencies == null) {
                issues += CompatibilityIssue(
                    DiagnosticLevel.UNKNOWN,
                    "依存情報を解析できません",
                    "「${parentName}」の依存情報が不正な形式です。",
                    parent.manifestPath
                )
                continue
            }
            dependencyCount += dependencies.size

            dependencies.forEach { dependency ->
                val identity = normalizeName(dependency.name)
                val selectedMatches = selectedByIdentity[identity].orEmpty()

                if (selectedMatches.size > 1) {
                    unresolvedDependencyCount++
                    val level = if (dependency.optional) DiagnosticLevel.WARNING else DiagnosticLevel.BLOCKING
                    issues += CompatibilityIssue(
                        level,
                        "依存MODが一意に決まりません",
                        "「${dependency.name}」に一致するファイルがプロファイル内に複数あります。重複を解消してください。"
                    )
                    return@forEach
                }

                if (selectedMatches.size == 1) {
                    val selectedDependency = selectedMatches.single()
                    when (satisfiesVersion(selectedDependency.version, dependency.version)) {
                        true -> Unit
                        false -> {
                            if (!dependency.optional) unresolvedDependencyCount++
                            issues += CompatibilityIssue(
                                if (dependency.optional) DiagnosticLevel.WARNING else DiagnosticLevel.BLOCKING,
                                "依存MODのバージョン不一致",
                                "「${dependency.name}」は ${dependency.version} が必要ですが、プロファイル内の登録版は ${selectedDependency.version ?: "不明"} です。"
                            )
                        }
                        null -> issues += CompatibilityIssue(
                            DiagnosticLevel.UNKNOWN,
                            "依存MODの版を照合できません",
                            "「${dependency.name}」のバージョン情報または制約形式が不足しています。"
                        )
                    }
                    return@forEach
                }

                val libraryMatches = libraryByIdentity[identity].orEmpty()
                if (libraryMatches.isEmpty()) {
                    if (dependency.optional) {
                        issues += CompatibilityIssue(
                            DiagnosticLevel.WARNING,
                            "任意依存MODが未登録",
                            "「${dependency.name}」は任意依存のため、未登録でもブロックしません。"
                        )
                    } else {
                        unresolvedDependencyCount++
                        issues += CompatibilityIssue(
                            DiagnosticLevel.BLOCKING,
                            "必須依存MODが見つかりません",
                            "「${parentName}」には「${dependency.name}」が必要ですが、プロファイルにも端末内のファイル一覧にも見つかりません。",
                            dependency.version.ifBlank { null }
                        )
                    }
                    return@forEach
                }

                val evaluated = libraryMatches.map { record ->
                    record to satisfiesVersion(record.metadata.version, dependency.version)
                }
                val compatible = evaluated.filter { it.second == true }
                if (compatible.size == 1) {
                    val match = compatible.single().first
                    val candidateGameCheck = if (
                        installedGameVersion.isNullOrBlank() || match.metadata.gameVersion.isNullOrBlank()
                    ) null else satisfiesVersion(installedGameVersion, match.metadata.gameVersion)
                    val candidateLoader = match.metadata.loader?.takeIf(String::isNotBlank)?.let(::normalizeName)
                    val selectedLoaderSet = loaders.map(::normalizeName).toSet()
                    val loaderConflict = candidateLoader != null &&
                        selectedLoaderSet.isNotEmpty() && candidateLoader !in selectedLoaderSet

                    if (candidateGameCheck == false) {
                        if (!dependency.optional) unresolvedDependencyCount++
                        issues += CompatibilityIssue(
                            if (dependency.optional) DiagnosticLevel.WARNING else DiagnosticLevel.BLOCKING,
                            "依存MODのゲーム版不一致",
                            "端末内の「${match.metadata.modName ?: dependency.name}」は ${match.metadata.gameVersion} 向けですが、端末のAmong Usは ${installedGameVersion ?: "不明"} です。追加候補にはしません。"
                        )
                        return@forEach
                    }
                    if (loaderConflict) {
                        if (!dependency.optional) unresolvedDependencyCount++
                        issues += CompatibilityIssue(
                            if (dependency.optional) DiagnosticLevel.WARNING else DiagnosticLevel.BLOCKING,
                            "依存MODのローダー不一致",
                            "端末内の「${match.metadata.modName ?: dependency.name}」は別のローダーを宣言しているため、追加候補にはしません。"
                        )
                        return@forEach
                    }

                    if (!dependency.optional) {
                        unresolvedDependencyCount++
                        suggestions.putIfAbsent(
                            match.file.id,
                            DependencyProfileSuggestion(
                                fileId = match.file.id,
                                fileName = match.file.displayName,
                                modName = match.metadata.modName ?: dependency.name,
                                version = match.metadata.version,
                                requiredBy = parentName
                            )
                        )
                        issues += CompatibilityIssue(
                            DiagnosticLevel.BLOCKING,
                            "依存MODをプロファイルに追加できます",
                            "「${dependency.name}」は端末内にありますが、現在のプロファイルには未登録です。下の追加ボタンから取り込めます。",
                            match.file.displayName
                        )
                    } else {
                        issues += CompatibilityIssue(
                            DiagnosticLevel.WARNING,
                            "任意依存MODがライブラリにあります",
                            "「${dependency.name}」は端末内にありますが、現在のプロファイルには含まれていません。"
                        )
                    }
                    if (!dependency.optional && !visitedFileIds.contains(match.metadata.fileId)) {
                        pending.addLast(match.metadata)
                    }
                    return@forEach
                }

                if (compatible.size > 1 || libraryMatches.size > 1) {
                    if (!dependency.optional) unresolvedDependencyCount++
                    issues += CompatibilityIssue(
                        if (dependency.optional) DiagnosticLevel.WARNING else DiagnosticLevel.BLOCKING,
                        "依存MODの候補が複数あります",
                        "「${dependency.name}」に一致するファイルが複数あるか、必要なバージョンを満たす候補を一つに絞れません。"
                    )
                    return@forEach
                }

                val onlyMatch = evaluated.single()
                when (onlyMatch.second) {
                    false -> {
                        if (!dependency.optional) unresolvedDependencyCount++
                        issues += CompatibilityIssue(
                            if (dependency.optional) DiagnosticLevel.WARNING else DiagnosticLevel.BLOCKING,
                            "依存MODのバージョン不一致",
                            "「${dependency.name}」は ${dependency.version} が必要ですが、端末内の登録版は ${onlyMatch.first.metadata.version ?: "不明"} です。"
                        )
                    }
                    null -> issues += CompatibilityIssue(
                        DiagnosticLevel.UNKNOWN,
                        "依存MODの版を照合できません",
                        "「${dependency.name}」の登録版またはバージョン制約の形式が不足しています。"
                    )
                    true -> Unit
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
            issues = issues.distinct(),
            dependencySuggestions = suggestions.values.toList(),
            dependencyGraph = DependencyGraphBuilder.build(files, analyses, selectedFileIds)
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

    private fun moduleIdentity(metadata: ModMetadata): String? {
        val identity = metadata.modId?.takeIf(String::isNotBlank)
            ?: metadata.modName?.takeIf(String::isNotBlank)
        return identity?.let(::normalizeName)?.takeIf(String::isNotBlank)
    }

    /**
     * Supports exact versions, comparison sets, caret/tilde ranges, interval notation,
     * and x or star wildcards. Unsupported syntax returns null (Unknown), never a false match.
     */
    fun satisfiesVersion(actual: String?, constraint: String): Boolean? {
        val expected = constraint.trim()
        if (expected.isBlank() || expected == "*" || expected.equals("x", true)) return true
        val parsedActual = parseVersion(actual ?: return null) ?: return null

        if (expected.startsWith("[") || expected.startsWith("(")) {
            if (expected.length < 3) return null
            val opening = expected.first()
            val closing = expected.last()
            if (opening !in "[(" || closing !in ")]") return null
            val comma = expected.indexOf(',')
            if (comma < 0 || comma != expected.lastIndexOf(',')) return null
            val lowerText = expected.substring(1, comma).trim()
            val upperText = expected.substring(comma + 1, expected.length - 1).trim()
            val lower = lowerText.takeIf(String::isNotBlank)?.let(::parseVersion)
            val upper = upperText.takeIf(String::isNotBlank)?.let(::parseVersion)
            if (lowerText.isNotBlank() && lower == null) return null
            if (upperText.isNotBlank() && upper == null) return null
            val lowerComparison = lower?.let { compareVersions(parsedActual, it) }
            val upperComparison = upper?.let { compareVersions(parsedActual, it) }
            val lowerOk = lowerComparison == null ||
                if (opening == '[') lowerComparison >= 0 else lowerComparison > 0
            val upperOk = upperComparison == null ||
                if (closing == ']') upperComparison <= 0 else upperComparison < 0
            return lowerOk && upperOk
        }

        if (expected.startsWith("^") || expected.startsWith("~")) {
            val target = parseVersion(expected.drop(1).trim()) ?: return null
            val comparison = compareVersions(parsedActual, target)
            if (comparison < 0) return false
            val upper = if (expected.startsWith("^")) caretUpperBound(target) else tildeUpperBound(target)
            return compareVersions(parsedActual, upper) < 0
        }

        if (WILDCARD_PATTERN.matches(expected)) {
            val parts = expected.removePrefix("v").removePrefix("V").split(".")
            var fixedCount = 0
            for (part in parts) {
                if (part == "*" || part.equals("x", true)) break
                if (part.toLongOrNull() == null) return null
                fixedCount++
            }
            if (fixedCount == 0) return true
            if (parsedActual.prerelease != null) return false
            for (index in 0 until fixedCount) {
                val wanted = parts[index].toLongOrNull() ?: return null
                if ((parsedActual.numbers.getOrElse(index) { 0L }) != wanted) return false
            }
            return true
        }

        val terms = expected.split(Regex("[,\\s]+")).filter(String::isNotBlank)
        if (terms.isEmpty()) return null
        if (terms.size > 1 || terms.any { COMPARATOR_PATTERN.matches(it) }) {
            for (term in terms) {
                val match = COMPARATOR_PATTERN.matchEntire(term) ?: return null
                val operator = match.groupValues[1].ifBlank { "=" }
                val target = parseVersion(match.groupValues[2]) ?: return null
                val comparison = compareVersions(parsedActual, target)
                val satisfied = when (operator) {
                    ">=" -> comparison >= 0
                    "<=" -> comparison <= 0
                    ">" -> comparison > 0
                    "<" -> comparison < 0
                    "=" -> comparison == 0
                    else -> return null
                }
                if (!satisfied) return false
            }
            return true
        }

        val target = parseVersion(expected) ?: return null
        return compareVersions(parsedActual, target) == 0
    }

    private fun parseVersion(raw: String): ParsedVersion? {
        val value = raw.trim().removePrefix("v").removePrefix("V")
        val match = VERSION_PATTERN.matchEntire(value) ?: return null
        val numbers = match.groupValues[1].split(".").map { it.toLongOrNull() ?: return null }
        val prerelease = match.groupValues[2].takeIf(String::isNotBlank)?.split(".")
        return ParsedVersion(numbers, prerelease)
    }

    private fun compareVersions(left: ParsedVersion, right: ParsedVersion): Int {
        for (index in 0 until maxOf(left.numbers.size, right.numbers.size)) {
            val a = left.numbers.getOrElse(index) { 0L }
            val b = right.numbers.getOrElse(index) { 0L }
            if (a != b) return a.compareTo(b)
        }
        val leftPre = left.prerelease
        val rightPre = right.prerelease
        if (leftPre == null && rightPre == null) return 0
        if (leftPre == null) return 1
        if (rightPre == null) return -1
        for (index in 0 until maxOf(leftPre.size, rightPre.size)) {
            if (index >= leftPre.size) return -1
            if (index >= rightPre.size) return 1
            val a = leftPre[index]
            val b = rightPre[index]
            val aNumber = a.toLongOrNull()
            val bNumber = b.toLongOrNull()
            val comparison = when {
                aNumber != null && bNumber != null -> aNumber.compareTo(bNumber)
                aNumber != null -> -1
                bNumber != null -> 1
                else -> a.compareTo(b)
            }
            if (comparison != 0) return comparison
        }
        return 0
    }

    private fun caretUpperBound(version: ParsedVersion): ParsedVersion {
        val values = version.numbers.toMutableList()
        while (values.size < 3) values.add(0L)
        val index = when {
            values[0] > 0L -> 0
            values[1] > 0L -> 1
            else -> 2
        }
        values[index] = values[index] + 1L
        for (next in index + 1 until values.size) values[next] = 0L
        return ParsedVersion(values, null)
    }

    private fun tildeUpperBound(version: ParsedVersion): ParsedVersion {
        val values = version.numbers.toMutableList()
        while (values.size < 3) values.add(0L)
        val index = if (version.numbers.size <= 1) 0 else 1
        values[index] = values[index] + 1L
        for (next in index + 1 until values.size) values[next] = 0L
        return ParsedVersion(values, null)
    }

    private fun normalizeName(value: String): String =
        value.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)

    private const val MAX_DEPENDENCIES = 500
    private const val DECLARED_CONFLICT_PREFIX = "Declared conflict: "
    private val SUPPORTED_TYPES = setOf("DLL", "ZIP", "AUMOD", "APK", "JSON", "XML", "ARCHIVE")
    // AUMOD manifests contain dependency declarations and can be selected as profile modules.
    // Never recommend Windows DLLs as Android dependency packages.
    private val DEPENDENCY_TYPES = setOf("ZIP", "AUMOD", "APK", "JSON", "XML", "ARCHIVE")
    private val VERSION_PATTERN =
        Regex("^([0-9]+(?:\\.[0-9]+)*)(?:-([0-9A-Za-z.-]+))?(?:\\+[0-9A-Za-z.-]+)?$")
    private val COMPARATOR_PATTERN = Regex("^(>=|<=|>|<|=)?(.+)$")
    private val WILDCARD_PATTERN = Regex("^[vV]?(?:[0-9]+|[xX*])(?:\\.(?:[0-9]+|[xX*])){0,3}$")
}
