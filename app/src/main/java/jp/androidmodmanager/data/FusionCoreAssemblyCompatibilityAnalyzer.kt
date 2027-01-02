package jp.androidmodmanager.data

import java.util.Locale

data class FusionCoreAssemblyIdentity(
    val name: String,
    val version: String,
    val relativePath: String,
    val isPlugin: Boolean,
    val typeDefinitions: List<AssemblyTypeDefinitionEvidence> = emptyList(),
    val apiSurfaceComplete: Boolean = true
)

data class FusionCorePluginAssembly(
    val fileName: String,
    val relativePath: String,
    val assemblyName: String?,
    val assemblyVersion: String?,
    val references: List<AssemblyReferenceEvidence>,
    val metadataParsed: Boolean,
    val typeReferences: List<AssemblyTypeReferenceEvidence> = emptyList(),
    val memberReferences: List<AssemblyMemberReferenceEvidence> = emptyList(),
    val typeDefinitions: List<AssemblyTypeDefinitionEvidence> = emptyList(),
    val apiSurfaceComplete: Boolean = true,
    val targetFrameworkMonikers: List<String> = emptyList(),
    val pinvokeMethodCount: Int? = null
)

enum class AssemblyDependencyFindingType {
    NOT_FOUND_IN_SCANNED_FOLDERS,
    VERSION_MISMATCH,
    DUPLICATE_ASSEMBLY_IDENTITY
}

enum class FusionCoreApiFindingType {
    TYPE_NOT_FOUND_IN_SCANNED_ASSEMBLY,
    METHOD_NOT_FOUND_ON_DECLARING_TYPE,
    FIELD_NOT_FOUND_ON_DECLARING_TYPE,
    METHOD_SIGNATURE_MISMATCH,
    FIELD_SIGNATURE_MISMATCH,
    MEMBER_SIGNATURE_UNKNOWN,
    METHOD_NOT_ACCESSIBLE,
    FIELD_NOT_ACCESSIBLE
}

data class FusionCoreApiFinding(
    val pluginFile: String,
    val assemblyName: String,
    val declaringType: String,
    val memberName: String?,
    val type: FusionCoreApiFindingType,
    val note: String,
    val requestedSignature: String? = null
)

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
    val apiFindings: List<FusionCoreApiFinding> = emptyList(),
    val uninspectedFiles: List<String>,
    val searchedFolders: List<String>,
    val scanTruncated: Boolean,
    val scannedAt: Long,
    val snrReadiness: FusionCoreSNRReadinessReport? = null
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
                if (findings.size >= MAX_FINDINGS) return@referenceLoop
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

        data class AvailableType(
            val assemblyName: String,
            val type: AssemblyTypeDefinitionEvidence,
            val relativePath: String,
            val apiSurfaceComplete: Boolean
        )

        val availableTypes = buildList {
            runtimeAssemblies.forEach { assembly ->
                assembly.typeDefinitions.forEach { type ->
                    add(AvailableType(assembly.name, type, assembly.relativePath, assembly.apiSurfaceComplete))
                }
            }
            pluginAssemblies.forEach { assembly ->
                val assemblyName = assembly.assemblyName ?: return@forEach
                assembly.typeDefinitions.forEach { type ->
                    add(AvailableType(assemblyName, type, assembly.relativePath, assembly.apiSurfaceComplete))
                }
            }
        }
        val typeGroups = availableTypes.groupBy {
            normalize(it.assemblyName) + "|" + normalize(it.type.fullName)
        }
        data class IndexedAvailableType(
            val available: AvailableType,
            val methodNames: Set<String>,
            val fieldNames: Set<String>,
            val methodsByName: Map<String, List<AssemblyMethodDefinitionEvidence>>,
            val fieldsByName: Map<String, List<AssemblyFieldDefinitionEvidence>>
        )

        val memberIndexByType = typeGroups.mapValues { (_, matching) ->
            matching.map { available ->
                IndexedAvailableType(
                    available = available,
                    methodNames = available.type.methodNames.toHashSet(),
                    fieldNames = available.type.fieldNames.toHashSet(),
                    methodsByName = available.type.methods.groupBy { it.name },
                    fieldsByName = available.type.fields.groupBy { it.name }
                )
            }
        }
        val scannedAssemblyNames = allAvailable.map { normalize(it.name) }.toSet()
        val apiFindings = mutableListOf<FusionCoreApiFinding>()

        pluginAssemblies.filter { it.metadataParsed }.forEach { plugin ->
            plugin.typeReferences.forEach typeLoop@{ reference ->
                if (apiFindings.size >= MAX_API_FINDINGS) return@typeLoop
                val targetAssembly = reference.assemblyName ?: return@typeLoop
                if (isFrameworkReference(targetAssembly)) return@typeLoop
                if (normalize(targetAssembly) !in scannedAssemblyNames) return@typeLoop
                val key = normalize(targetAssembly) + "|" + normalize(reference.fullName)
                val matchingTypes = typeGroups[key].orEmpty()
                val targetAssemblies = allAvailable.filter {
                    normalize(it.name) == normalize(targetAssembly)
                }
                val inspectedTarget = targetAssemblies.isNotEmpty() && targetAssemblies.all { available ->
                    if (available.isPlugin) {
                        pluginAssemblies.firstOrNull { it.relativePath == available.relativePath }?.apiSurfaceComplete == true
                    } else {
                        runtimeAssemblies.firstOrNull { it.relativePath == available.relativePath }?.apiSurfaceComplete == true
                    }
                }
                if (matchingTypes.isEmpty() && inspectedTarget) {
                    apiFindings += FusionCoreApiFinding(
                        pluginFile = plugin.relativePath,
                        assemblyName = targetAssembly,
                        declaringType = reference.fullName,
                        memberName = null,
                        type = FusionCoreApiFindingType.TYPE_NOT_FOUND_IN_SCANNED_ASSEMBLY,
                        note = "同名Assemblyは確認できましたが、解析できたTypeDef一覧にこの型がありません。型転送・ネスト型・未走査領域は未対応のため、存在しないと断定せず要確認として扱います。"
                    )
                }
            }

            plugin.memberReferences.forEach memberLoop@{ member ->
                if (apiFindings.size >= MAX_API_FINDINGS) return@memberLoop
                val targetAssembly = member.assemblyName ?: return@memberLoop
                if (isFrameworkReference(targetAssembly)) return@memberLoop
                if (normalize(targetAssembly) !in scannedAssemblyNames) return@memberLoop
                val key = normalize(targetAssembly) + "|" + normalize(member.declaringType)
                val indexedTypes = memberIndexByType[key].orEmpty()
                if (indexedTypes.isEmpty()) return@memberLoop
                val matchingTypes = indexedTypes.map { it.available }

                val methodCandidates = indexedTypes.flatMap { indexed ->
                    indexed.methodsByName[member.memberName].orEmpty().map { indexed.available to it }
                }
                val fieldCandidates = indexedTypes.flatMap { indexed ->
                    indexed.fieldsByName[member.memberName].orEmpty().map { indexed.available to it }
                }
                val memberExists = when (member.kind) {
                    AssemblyMemberKind.METHOD -> methodCandidates.isNotEmpty() ||
                        indexedTypes.any { member.memberName in it.methodNames }
                    AssemblyMemberKind.FIELD -> fieldCandidates.isNotEmpty() ||
                        indexedTypes.any { member.memberName in it.fieldNames }
                }

                if (!memberExists && matchingTypes.all { it.apiSurfaceComplete }) {
                    apiFindings += FusionCoreApiFinding(
                        pluginFile = plugin.relativePath,
                        assemblyName = targetAssembly,
                        declaringType = member.declaringType,
                        memberName = member.memberName,
                        type = when (member.kind) {
                            AssemblyMemberKind.METHOD -> FusionCoreApiFindingType.METHOD_NOT_FOUND_ON_DECLARING_TYPE
                            AssemblyMemberKind.FIELD -> FusionCoreApiFindingType.FIELD_NOT_FOUND_ON_DECLARING_TYPE
                        },
                        note = "参照先の型は見つかりましたが、同じ型に同名メンバーが定義されていません。継承メンバー・インターフェース実装・拡張メソッドは完全には解決しないため、実行不能の確定ではなくAPI不一致候補です。"
                    )
                } else {
                    fun addUnknownSignature(note: String) {
                        apiFindings += FusionCoreApiFinding(
                            pluginFile = plugin.relativePath,
                            assemblyName = targetAssembly,
                            declaringType = member.declaringType,
                            memberName = member.memberName,
                            type = FusionCoreApiFindingType.MEMBER_SIGNATURE_UNKNOWN,
                            note = note,
                            requestedSignature = member.normalizedSignature
                        )
                    }

                    if (member.normalizedSignature == null) {
                        addUnknownSignature(
                            "MODが参照するCLRメンバー署名をこの解析器ではデコードできませんでした。名前が一致していても、オーバーロード・引数型・戻り値型の互換性は未判定です。"
                        )
                        return@memberLoop
                    }
                    if (!matchingTypes.all { it.apiSurfaceComplete }) {
                        addUnknownSignature(
                            "参照先のAPI定義一覧が不完全なため、メンバー署名を完全照合できませんでした。"
                        )
                        return@memberLoop
                    }

                    when (member.kind) {
                        AssemblyMemberKind.METHOD -> {
                            val candidates = methodCandidates.map { it.second }
                            val signaturesComplete = candidates.isNotEmpty() && candidates.all {
                                it.normalizedSignature != null
                            }
                            if (!signaturesComplete) {
                                addUnknownSignature(
                                    "参照先メソッドの少なくとも1つのオーバーロード署名をデコードできず、互換性を確定できませんでした。"
                                )
                            } else {
                                val exactVisible = candidates.any {
                                    it.normalizedSignature == member.normalizedSignature && it.externallyVisible
                                }
                                val exactNonVisible = candidates.any {
                                    it.normalizedSignature == member.normalizedSignature && !it.externallyVisible
                                }
                                if (!exactVisible && exactNonVisible) {
                                    apiFindings += FusionCoreApiFinding(
                                        pluginFile = plugin.relativePath,
                                        assemblyName = targetAssembly,
                                        declaringType = member.declaringType,
                                        memberName = member.memberName,
                                        type = FusionCoreApiFindingType.METHOD_NOT_ACCESSIBLE,
                                        note = "同名・同一シグネチャのメソッドは見つかりましたが、公開または派生型からアクセス可能な可視性ではありません。明示的インターフェース実装・継承解決は未対応なので要確認です。",
                                        requestedSignature = member.normalizedSignature
                                    )
                                } else if (!exactVisible && !exactNonVisible) {
                                    apiFindings += FusionCoreApiFinding(
                                        pluginFile = plugin.relativePath,
                                        assemblyName = targetAssembly,
                                        declaringType = member.declaringType,
                                        memberName = member.memberName,
                                        type = FusionCoreApiFindingType.METHOD_SIGNATURE_MISMATCH,
                                        note = "同名メソッドはありますが、読めた引数・戻り値・ジェネリック数・static/instance情報の署名が一致しません。オーバーロード候補を区別したAPI差分です。実行不能の確定ではありません。",
                                        requestedSignature = member.normalizedSignature
                                    )
                                }
                            }
                        }
                        AssemblyMemberKind.FIELD -> {
                            val candidates = fieldCandidates.map { it.second }
                            val signaturesComplete = candidates.isNotEmpty() && candidates.all {
                                it.normalizedSignature != null
                            }
                            if (!signaturesComplete) {
                                addUnknownSignature(
                                    "参照先フィールドの署名を完全にデコードできず、フィールド型の互換性は未判定です。"
                                )
                            } else {
                                val exactVisible = candidates.any {
                                    it.normalizedSignature == member.normalizedSignature && it.externallyVisible
                                }
                                val exactNonVisible = candidates.any {
                                    it.normalizedSignature == member.normalizedSignature && !it.externallyVisible
                                }
                                if (!exactVisible && exactNonVisible) {
                                    apiFindings += FusionCoreApiFinding(
                                        pluginFile = plugin.relativePath,
                                        assemblyName = targetAssembly,
                                        declaringType = member.declaringType,
                                        memberName = member.memberName,
                                        type = FusionCoreApiFindingType.FIELD_NOT_ACCESSIBLE,
                                        note = "同名・同一シグネチャのフィールドは見つかりましたが、公開または派生型からアクセス可能な可視性ではありません。要確認です。",
                                        requestedSignature = member.normalizedSignature
                                    )
                                } else if (!exactVisible && !exactNonVisible) {
                                    apiFindings += FusionCoreApiFinding(
                                        pluginFile = plugin.relativePath,
                                        assemblyName = targetAssembly,
                                        declaringType = member.declaringType,
                                        memberName = member.memberName,
                                        type = FusionCoreApiFindingType.FIELD_SIGNATURE_MISMATCH,
                                        note = "同名フィールドはありますが、読めたフィールド型の署名が一致しません。実行不能の確定ではなくAPI差分候補です。",
                                        requestedSignature = member.normalizedSignature
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        val resultTruncated = scanTruncated || findings.size >= MAX_FINDINGS || apiFindings.size >= MAX_API_FINDINGS

        val distinctApiFindings = apiFindings.distinctBy {
            listOf(
                it.pluginFile,
                normalize(it.assemblyName),
                normalize(it.declaringType),
                it.memberName.orEmpty(),
                it.type.name
            ).joinToString("|")
        }.take(MAX_API_FINDINGS)

        val distinctFindings = findings.distinctBy {
            listOf(
                it.pluginFile,
                normalize(it.dependencyName),
                it.requiredVersion,
                it.type.name,
                it.availableVersions.joinToString(",")
            ).joinToString("|")
        }.take(MAX_FINDINGS)

        val snrReadiness = FusionCoreSNRReadinessAnalyzer.analyze(
            runtimeAssemblies = runtimeAssemblies,
            pluginAssemblies = pluginAssemblies,
            dependencyFindings = distinctFindings,
            apiFindings = distinctApiFindings,
            uninspectedFiles = uninspectedFiles,
            scanTruncated = resultTruncated
        )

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
        val missingTypes = distinctApiFindings.count {
            it.type == FusionCoreApiFindingType.TYPE_NOT_FOUND_IN_SCANNED_ASSEMBLY
        }
        val missingMembers = distinctApiFindings.size - missingTypes

        val status = when {
            runtimeDllsSeen == 0 && pluginDllsSeen == 0 ->
                "FusionCoreのDLLを確認できませんでした"
            parsedPlugins == 0 ->
                "MOD DLLのAssemblyメタデータを読み取れませんでした"
            distinctFindings.isEmpty() && distinctApiFindings.isEmpty() && unparsedPlugins == 0 && !resultTruncated ->
                "読み取れた依存参照・API参照に不一致は見つかりませんでした"
            else -> "依存DLLまたはAPI参照に確認候補があります"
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
            if (missingTypes > 0) append(" 型が見つからない候補 ").append(missingTypes).append("件。")
            if (missingMembers > 0) append(" メソッド・フィールドが見つからない候補 ").append(missingMembers).append("件。")
            if (unparsedPlugins > 0) append(" メタデータ未解析のMOD DLL ").append(unparsedPlugins).append("件。")
            if (uninspectedFiles.isNotEmpty()) append(" 読み取り不能・範囲外ファイル ").append(uninspectedFiles.size).append("件。")
            if (resultTruncated) append(" 安全上限により走査または診断結果を一部省略しました。")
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
            apiFindings = distinctApiFindings,
            uninspectedFiles = uninspectedFiles.distinct().take(MAX_UNINSPECTED_FILES),
            searchedFolders = searchedFolders.distinct().take(MAX_SEARCHED_FOLDERS),
            scanTruncated = resultTruncated,
            scannedAt = scannedAt,
            snrReadiness = snrReadiness
        )
    }

    private fun isFrameworkReference(name: String): Boolean {
        val value = normalize(name)
        return value == "mscorlib" ||
            value == "netstandard" ||
            value == "system" ||
            value == "systemprivatecorelib" ||
            value.startsWith("system") ||
            value == "microsoftcsharp" ||
            value == "microsoftvisualbasic"
    }

    private fun normalize(value: String): String =
        value.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)

    private const val MAX_FINDINGS = 2_000
    private const val MAX_API_FINDINGS = 2_000
    private const val MAX_UNINSPECTED_FILES = 100
    private const val MAX_SEARCHED_FOLDERS = 12
}
