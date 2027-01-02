package jp.androidmodmanager.data

import java.util.Locale

data class FusionCoreAssemblyIdentity(
    val name: String,
    val version: String,
    val relativePath: String,
    val isPlugin: Boolean
)

data class FusionCorePluginAssembly(
    val fileName: String,
    val relativePath: String,
    val assemblyName: String?,
    val assemblyVersion: String?,
    val references: List<AssemblyReferenceEvidence>,
    val metadataParsed: Boolean
)

enum class AssemblyDependencyFindingType {
    NOT_FOUND_IN_SCANNED_FOLDERS,
    VERSION_MISMATCH,
    DUPLICATE_ASSEMBLY_IDENTITY
}

data class FusionCoreAssemblyDependencyFinding(
    val pluginFile: String,
    val dependencyName: String,
    val requiredVersion: String,
    val availableVersions: List<String>,
    val type: AssemblyDependencyFindingType,
    val note: String
)

data class FusionCoreAssemblyCompatibilityReport(
    val status: String,
    val details: String,
    val runtimeDllsSeen: Int,
    val runtimeAssembliesParsed: Int,
    val pluginDllsSeen: Int,
    val pluginAssembliesParsed: Int,
    val referencesChecked: Int,
    val findings: List<FusionCoreAssemblyDependencyFinding>,
    val uninspectedFiles: List<String>,
    val searchedFolders: List<String>,
    val scanTruncated: Boolean,
    val scannedAt: Long
)

/**
 * Compares real AssemblyRef rows from installed plugin DLLs with Assembly identities
 * observed in FusionCore BepInEx/core, BepInEx/interop and the plugin folders.
 *
 * This is a read-only static inventory. A missing item means only that it was not
 * found in the scanned folders, not that the runtime cannot resolve it elsewhere.
 * Version differences are reported as evidence and never treated as automatic proof
 * of incompatibility.
 */
object FusionCoreAssemblyCompatibilityAnalyzer {
    fun analyze(
        runtimeAssemblies: List<FusionCoreAssemblyIdentity>,
        pluginAssemblies: List<FusionCorePluginAssembly>,
        runtimeDllsSeen: Int,
        pluginDllsSeen: Int,
        uninspectedFiles: List<String>,
        searchedFolders: List<String>,
        scanTruncated: Boolean,
        scannedAt: Long = System.currentTimeMillis()
    ): FusionCoreAssemblyCompatibilityReport {
        val allAvailable = (runtimeAssemblies + pluginAssemblies.mapNotNull { plugin ->
            val name = plugin.assemblyName ?: return@mapNotNull null
            val version = plugin.assemblyVersion ?: return@mapNotNull null
            FusionCoreAssemblyIdentity(name, version, plugin.relativePath, isPlugin = true)
        })
        val byName = allAvailable.groupBy { normalize(it.name) }
        val findings = mutableListOf<FusionCoreAssemblyDependencyFinding>()
        var referencesChecked = 0

        pluginAssemblies.filter { it.metadataParsed }.forEach { plugin ->
            plugin.references.forEach referenceLoop@{ reference ->
                if (isFrameworkReference(reference.name)) return@referenceLoop
                referencesChecked++
                val matching = byName[normalize(reference.name)]
                    .orEmpty()
                    .filterNot { it.relativePath == plugin.relativePath }

                if (matching.isEmpty()) {
                    findings += FusionCoreAssemblyDependencyFinding(
                        pluginFile = plugin.relativePath,
                        dependencyName = reference.name,
                        requiredVersion = reference.version,
                        availableVersions = emptyList(),
                        type = AssemblyDependencyFindingType.NOT_FOUND_IN_SCANNED_FOLDERS,
                        note = "BepInEx/core・interop・pluginsの読み取り範囲では同名Assemblyを確認できませんでした。別フォルダーや実行時提供の可能性があるため、未検出であり欠落確定ではありません。"
                    )
                    return@referenceLoop
                }

                val versions = matching.map { it.version }.distinct().sorted()
                if (versions.size > 1) {
                    findings += FusionCoreAssemblyDependencyFinding(
                        pluginFile = plugin.relativePath,
                        dependencyName = reference.name,
                        requiredVersion = reference.version,
                        availableVersions = versions,
                        type = AssemblyDependencyFindingType.DUPLICATE_ASSEMBLY_IDENTITY,
                        note = "同名Assemblyが複数のバージョンで見つかりました。実際にどのDLLが解決されるかはロード順・依存関係に左右されるため、ログで確認してください。"
                    )
                } else if (versions.singleOrNull() != reference.version) {
                    findings += FusionCoreAssemblyDependencyFinding(
                        pluginFile = plugin.relativePath,
                        dependencyName = reference.name,
                        requiredVersion = reference.version,
                        availableVersions = versions,
                        type = AssemblyDependencyFindingType.VERSION_MISMATCH,
                        note = "要求バージョンと読み取り範囲で見つかったAssemblyバージョンが異なります。実際のAPI互換性・バインド結果は実行ログで確認してください。"
                    )
                }
            }
        }

        val distinctFindings = findings.distinctBy {
            listOf(
                it.pluginFile,
                normalize(it.dependencyName),
                it.requiredVersion,
                it.type.name,
                it.availableVersions.joinToString(",")
            ).joinToString("|")
        }.take(MAX_FINDINGS)

        val parsedRuntime = runtimeAssemblies.size
        val parsedPlugins = pluginAssemblies.count { it.metadataParsed }
        val unparsedPlugins = pluginAssemblies.count { !it.metadataParsed }
        val missing = distinctFindings.count {
            it.type == AssemblyDependencyFindingType.NOT_FOUND_IN_SCANNED_FOLDERS
        }
        val versionMismatches = distinctFindings.count {
            it.type == AssemblyDependencyFindingType.VERSION_MISMATCH
        }
        val duplicates = distinctFindings.count {
            it.type == AssemblyDependencyFindingType.DUPLICATE_ASSEMBLY_IDENTITY
        }

        val status = when {
            runtimeDllsSeen == 0 && pluginDllsSeen == 0 ->
                "FusionCoreのDLLを確認できませんでした"
            parsedPlugins == 0 ->
                "MOD DLLのAssemblyメタデータを読み取れませんでした"
            distinctFindings.isEmpty() && unparsedPlugins == 0 && !scanTruncated ->
                "読み取れた依存参照に不一致は見つかりませんでした"
            else -> "依存DLLの未検出・バージョン差・重複候補があります"
        }

        val details = buildString {
            append("runtime DLL ")
            append(runtimeDllsSeen)
            append("件（Assembly解析 ")
            append(parsedRuntime)
            append("件）、plugin DLL ")
            append(pluginDllsSeen)
            append("件（Assembly解析 ")
            append(parsedPlugins)
            append("件）、確認した外部参照 ")
            append(referencesChecked)
            append("件。")
            if (missing > 0) append(" 未検出候補 ").append(missing).append("件。")
            if (versionMismatches > 0) append(" バージョン差 ").append(versionMismatches).append("件。")
            if (duplicates > 0) append(" 同名・複数版 ").append(duplicates).append("件。")
            if (unparsedPlugins > 0) append(" メタデータ未解析のMOD DLL ").append(unparsedPlugins).append("件。")
            if (uninspectedFiles.isNotEmpty()) append(" 読み取り不能・範囲外ファイル ").append(uninspectedFiles.size).append("件。")
            if (scanTruncated) append(" 安全上限により走査を一部省略しました。")
            append(" この結果は指定フォルダー内の静的照合で、実機ロード成功の証明ではありません。")
        }

        return FusionCoreAssemblyCompatibilityReport(
            status = status,
            details = details,
            runtimeDllsSeen = runtimeDllsSeen,
            runtimeAssembliesParsed = parsedRuntime,
            pluginDllsSeen = pluginDllsSeen,
            pluginAssembliesParsed = parsedPlugins,
            referencesChecked = referencesChecked,
            findings = distinctFindings,
            uninspectedFiles = uninspectedFiles.distinct().take(MAX_UNINSPECTED_FILES),
            searchedFolders = searchedFolders.distinct().take(MAX_SEARCHED_FOLDERS),
            scanTruncated = scanTruncated,
            scannedAt = scannedAt
        )
    }

    private fun isFrameworkReference(name: String): Boolean {
        val value = normalize(name)
        return value == "mscorlib" ||
            value == "netstandard" ||
            value == "system" ||
            value == "systemprivat ecorelib".replace(" ", "") ||
            value.startsWith("system") ||
            value == "microsoftcsharp" ||
            value == "microsoftvisualbasic"
    }

    private fun normalize(value: String): String =
        value.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)

    private const val MAX_FINDINGS = 2_000
    private const val MAX_UNINSPECTED_FILES = 100
    private const val MAX_SEARCHED_FOLDERS = 12
}
