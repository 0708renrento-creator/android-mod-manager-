package jp.androidmodmanager.data

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipFile

internal enum class AumodEntrypointStatus {
    VERIFIED_BEPINEX_IL2CPP_PLUGIN,
    INVALID_PACKAGE_PAYLOAD,
    ENTRYPOINT_TOO_LARGE_TO_INSPECT,
    ENTRYPOINT_METADATA_UNKNOWN,
    BEPINPLUGIN_ATTRIBUTE_MISSING,
    NO_CONCRETE_PLUGIN_CLASS,
    PLUGIN_CONSTRUCTOR_NOT_FOUND,
    PLUGIN_LOAD_OVERRIDE_MISSING,
    PLUGIN_LOAD_OVERRIDE_UNKNOWN,
    PROCESS_FILTER_MISMATCH,
    PROCESS_FILTER_UNKNOWN,
    BEPINPLUGIN_METADATA_INVALID,
    BEPINPLUGIN_METADATA_UNKNOWN,
    NOT_BEPINEX_IL2CPP_PLUGIN,
    BASE_TYPE_CHAIN_UNKNOWN
}

internal data class AumodBepInExEntrypointReport(
    val status: AumodEntrypointStatus,
    val pluginTypes: List<String>,
    val details: String
) {
    val isVerified: Boolean
        get() = status == AumodEntrypointStatus.VERIFIED_BEPINEX_IL2CPP_PLUGIN
}

/**
 * Verifies the part of BepInEx's documented IL2CPP discovery contract that can be
 * established from ECMA-335 metadata without loading the assembly:
 * - a concrete type has [BepInPlugin] metadata;
 * - that type inherits BepInEx.Unity.IL2CPP.BasePlugin, directly or through
 *   another managed assembly included in the same AUMOD package.
 *
 * Anything that cannot be resolved statically remains Unknown and is not treated as
 * a valid plugin. This is a deployment gate, not a guarantee of runtime compatibility.
 */
internal object AumodBepInExEntrypointAnalyzer {
    private const val BASE_PLUGIN_TYPE = "BepInEx.Unity.IL2CPP.BasePlugin"
    private const val BASE_PLUGIN_ASSEMBLY = "BepInEx.Unity.IL2CPP"
    private const val MAX_SINGLE_ASSEMBLY_BYTES = 8L * 1024L * 1024L
    private const val MAX_TOTAL_ASSEMBLY_BYTES = 32L * 1024L * 1024L
    private const val MAX_ASSEMBLIES = 16

    private enum class InheritanceResult { YES, NO, UNKNOWN }
    private enum class PluginMetadataResult { VALID, INVALID, UNKNOWN }
    private enum class PluginLoadResult { FOUND, MISSING, UNKNOWN }
    private enum class PluginProcessResult { MATCH, NOT_SPECIFIED, MISMATCH, UNKNOWN }

    private const val BASE_PLUGIN_LOAD_SIGNATURE =
        "method[cc=0;generic=0;hasThis=true;explicitThis=false;sentinel=false;return=void;parameters=]"

    private val pluginGuidPattern = Regex("[A-Za-z0-9._-]{1,512}")
    // BepInEx first parses SemanticVersioning.Version (strict SemVer), then falls back
    // to System.Version, which accepts 2-4 numeric components and leading zeroes.
    private val pluginSemanticVersionPattern = Regex(
        """^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-(?:0|[1-9]\d*|[0-9A-Za-z-]*[A-Za-z-][0-9A-Za-z-]*)(?:\.(?:0|[1-9]\d*|[0-9A-Za-z-]*[A-Za-z-][0-9A-Za-z-]*))*)?(?:\+[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*)?$"""
    )
    private val pluginLegacyVersionPattern = Regex("""^\d+\.\d+(?:\.\d+){0,2}$""")

    fun inspectArchive(
        archiveFile: File,
        inspection: AumodPackageInspection
    ): AumodBepInExEntrypointReport {
        if (!archiveFile.isFile) {
            return report(AumodEntrypointStatus.INVALID_PACKAGE_PAYLOAD, "AUMODアーカイブが見つかりません。")
        }

        val managedDeclarations = inspection.manifest.files.filter {
            it.role == "entrypoint" || it.role == "managed-library"
        }
        if (managedDeclarations.isEmpty() || managedDeclarations.size > MAX_ASSEMBLIES) {
            return report(
                AumodEntrypointStatus.ENTRYPOINT_METADATA_UNKNOWN,
                "AUMODのmanaged assembly一覧が空、または解析上限を超えています。"
            )
        }

        val entryPath = inspection.manifest.entryAssembly
        val entryDeclaration = managedDeclarations.singleOrNull { it.path == entryPath }
            ?: return report(
                AumodEntrypointStatus.INVALID_PACKAGE_PAYLOAD,
                "manifestのentryAssemblyとmanaged assembly宣言が一致しません。"
            )

        val evidenceByAssemblyName = linkedMapOf<String, ManagedAssemblyMetadataEvidence>()
        var entryEvidence: ManagedAssemblyMetadataEvidence? = null
        var totalRead = 0L
        try {
            ZipFile(archiveFile).use { zip ->
                for (declaration in managedDeclarations) {
                    val entry = zip.getEntry(declaration.path)
                        ?: return report(
                            AumodEntrypointStatus.INVALID_PACKAGE_PAYLOAD,
                            "managed assemblyがZIP内にありません：${declaration.path}"
                        )
                    if (entry.isDirectory || entry.size !in 1L..MAX_SINGLE_ASSEMBLY_BYTES) {
                        return report(
                            AumodEntrypointStatus.ENTRYPOINT_TOO_LARGE_TO_INSPECT,
                            "assemblyが現在の安全な解析上限（1件8MiB）を超えているか、ファイルではありません：${declaration.path}"
                        )
                    }
                    totalRead += entry.size
                    if (totalRead > MAX_TOTAL_ASSEMBLY_BYTES) {
                        return report(
                            AumodEntrypointStatus.ENTRYPOINT_TOO_LARGE_TO_INSPECT,
                            "managed assemblyの合計が解析上限（32MiB）を超えています。"
                        )
                    }
                    val bytes = zip.getInputStream(entry).use { input ->
                        val output = ByteArrayOutputStream(minOf(entry.size.toInt(), 64 * 1024))
                        val buffer = ByteArray(32 * 1024)
                        var countTotal = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (count == 0) continue
                            countTotal += count
                            if (countTotal > MAX_SINGLE_ASSEMBLY_BYTES) {
                                return report(
                                    AumodEntrypointStatus.ENTRYPOINT_TOO_LARGE_TO_INSPECT,
                                    "展開後assemblyが解析上限（8MiB）を超えています：${declaration.path}"
                                )
                            }
                            output.write(buffer, 0, count)
                        }
                        if (countTotal != entry.size) {
                            return report(
                                AumodEntrypointStatus.INVALID_PACKAGE_PAYLOAD,
                                "ZIP中央ディレクトリのサイズと読み取りサイズが一致しません：${declaration.path}"
                            )
                        }
                        output.toByteArray()
                    }
                    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
                        .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
                    if (!digest.equals(declaration.sha256, ignoreCase = true)) {
                        return report(
                            AumodEntrypointStatus.INVALID_PACKAGE_PAYLOAD,
                            "assemblyのSHA-256がmanifestと一致しません：${declaration.path}"
                        )
                    }

                    val evidence = ManagedAssemblyMetadataInspector.inspect(bytes)
                    if (!evidence.metadataParsed || !evidence.apiSurfaceComplete ||
                        evidence.assemblyName.isNullOrBlank()
                    ) {
                        return report(
                            AumodEntrypointStatus.ENTRYPOINT_METADATA_UNKNOWN,
                            "BepInExプラグイン型の継承関係を完全に検証できませんでした：${declaration.path}"
                        )
                    }
                    if (declaration.path == entryPath) entryEvidence = evidence
                    val key = evidence.assemblyName.lowercase(Locale.ROOT)
                    if (evidenceByAssemblyName.put(key, evidence) != null) {
                        return report(
                            AumodEntrypointStatus.INVALID_PACKAGE_PAYLOAD,
                            "同じAssembly名を持つmanaged DLLが複数あります：${evidence.assemblyName}"
                        )
                    }
                }
            }
        } catch (error: Exception) {
            return report(
                AumodEntrypointStatus.INVALID_PACKAGE_PAYLOAD,
                "AUMODのentrypoint metadataを読み取れませんでした：${error.message ?: error.javaClass.simpleName}"
            )
        }

        val entryMetadata = entryEvidence


        if (entryMetadata == null || !entryMetadata.metadataParsed || !entryMetadata.apiSurfaceComplete) {
            return report(
                AumodEntrypointStatus.ENTRYPOINT_METADATA_UNKNOWN,
                "entryAssemblyのCLR metadataを完全に確認できませんでした。"
            )
        }

        val pluginAttributeTypes = entryMetadata.bepInPluginAttributedTypeNames.toSet()
        if (pluginAttributeTypes.isEmpty()) {
            return report(
                AumodEntrypointStatus.BEPINPLUGIN_ATTRIBUTE_MISSING,
                "entryAssemblyにBepInEx.BepInPlugin属性を持つクラスが見つかりません。BepInEx ChainloaderはこのDLLをプラグインとして認識できません。"
            )
        }

        val candidates = entryMetadata.typeDefinitions.filter {
            it.fullName in pluginAttributeTypes && !it.isAbstract && !it.isInterface
        }
        if (candidates.isEmpty()) {
            return report(
                AumodEntrypointStatus.NO_CONCRETE_PLUGIN_CLASS,
                "BepInPlugin属性はありますが、abstract/interfaceではない具体的なプラグインクラスがありません。"
            )
        }
        val validMetadataCandidates = candidates.filter { candidate ->
            pluginMetadataResult(entryMetadata, candidate) == PluginMetadataResult.VALID
        }
        val unknownMetadata = candidates.any {
            pluginMetadataResult(entryMetadata, it) == PluginMetadataResult.UNKNOWN
        }
        if (validMetadataCandidates.isEmpty()) {
            return if (unknownMetadata) {
                report(
                    AumodEntrypointStatus.BEPINPLUGIN_METADATA_UNKNOWN,
                    "BepInPlugin属性のGUID・Name・Versionを安全に読み取れませんでした。"
                )
            } else {
                report(
                    AumodEntrypointStatus.BEPINPLUGIN_METADATA_INVALID,
                    "BepInPlugin属性のGUIDまたはVersionがBepInEx Chainloaderの条件を満たしていません。"
                )
            }
        }
        val instantiableCandidates = validMetadataCandidates.filter(::hasPublicParameterlessConstructor)
        if (instantiableCandidates.isEmpty()) {
            return report(
                AumodEntrypointStatus.PLUGIN_CONSTRUCTOR_NOT_FOUND,
                "BepInPlugin属性付きクラスに、ChainloaderがActivator.CreateInstanceで生成できるpublic引数なしコンストラクターがありません。"
            )
        }

        val allEvidence = evidenceByAssemblyName.values.toList()
        val processCompatibleCandidates = mutableListOf<AssemblyTypeDefinitionEvidence>()
        var processFilterUnknown = false
        instantiableCandidates.forEach { candidate ->
            when (processFilterResult(entryMetadata, candidate, allEvidence)) {
                PluginProcessResult.MATCH, PluginProcessResult.NOT_SPECIFIED ->
                    processCompatibleCandidates += candidate
                PluginProcessResult.MISMATCH -> Unit
                PluginProcessResult.UNKNOWN -> processFilterUnknown = true
            }
        }
        if (processCompatibleCandidates.isEmpty()) {
            return if (processFilterUnknown) {
                report(
                    AumodEntrypointStatus.PROCESS_FILTER_UNKNOWN,
                    "BepInProcess属性を完全に読み取れず、Among Us向けか確認できません。"
                )
            } else {
                report(
                    AumodEntrypointStatus.PROCESS_FILTER_MISMATCH,
                    "このプラグインのBepInProcess属性はAmong Us（Among Us.exe）を対象にしていません。"
                )
            }
        }

        val loadVerifiedCandidates = mutableListOf<AssemblyTypeDefinitionEvidence>()
        var loadUnknown = false
        processCompatibleCandidates.forEach { candidate ->
            when (findConcreteLoadImplementation(entryMetadata, candidate, allEvidence, mutableSetOf(), 0)) {
                PluginLoadResult.FOUND -> loadVerifiedCandidates += candidate
                PluginLoadResult.UNKNOWN -> loadUnknown = true
                PluginLoadResult.MISSING -> Unit
            }
        }
        if (loadVerifiedCandidates.isEmpty()) {
            return if (loadUnknown) {
                report(
                    AumodEntrypointStatus.PLUGIN_LOAD_OVERRIDE_UNKNOWN,
                    "BepInEx BasePlugin.Load()に対応する具象オーバーライドを完全に確認できませんでした。"
                )
            } else {
                report(
                    AumodEntrypointStatus.PLUGIN_LOAD_OVERRIDE_MISSING,
                    "BepInEx BasePlugin.Load()を実装するpublic・instance・virtual overrideがありません。Chainloaderはこのプラグインを読み込めません。"
                )
            }
        }

        val verified = mutableListOf<String>()
        var unknown = false
        loadVerifiedCandidates.forEach { candidate ->
            when (inheritsBasePlugin(entryMetadata, candidate, allEvidence, mutableSetOf(), 0)) {
                InheritanceResult.YES -> verified += candidate.fullName
                InheritanceResult.UNKNOWN -> unknown = true
                InheritanceResult.NO -> Unit
            }
        }

        if (verified.isNotEmpty()) {
            return report(
                AumodEntrypointStatus.VERIFIED_BEPINEX_IL2CPP_PLUGIN,
                "BepInPlugin属性付きの具体クラスがBepInEx.Unity.IL2CPP.BasePluginを継承していることを確認しました。",
                verified.distinct()
            )
        }
        if (unknown) {
            return report(
                AumodEntrypointStatus.BASE_TYPE_CHAIN_UNKNOWN,
                "BepInPlugin属性付きクラスはありますが、BasePluginまでの継承経路を完全には解決できません。"
            )
        }
        return report(
            AumodEntrypointStatus.NOT_BEPINEX_IL2CPP_PLUGIN,
            "BepInPlugin属性付きクラスはありますが、BepInEx.Unity.IL2CPP.BasePluginを継承していません。別のローダー向けDLLの可能性があります。"
        )
    }

    /** Pure metadata resolver used by archive inspection and unit tests. */
    internal fun analyzeMetadata(
        entry: ManagedAssemblyMetadataEvidence,
        managedLibraries: List<ManagedAssemblyMetadataEvidence> = emptyList()
    ): AumodBepInExEntrypointReport {
        if (!entry.metadataParsed || !entry.apiSurfaceComplete || entry.assemblyName.isNullOrBlank()) {
            return report(AumodEntrypointStatus.ENTRYPOINT_METADATA_UNKNOWN, "entryAssemblyのCLR metadataが不完全です。")
        }
        val attributes = entry.bepInPluginAttributedTypeNames.toSet()
        if (attributes.isEmpty()) {
            return report(AumodEntrypointStatus.BEPINPLUGIN_ATTRIBUTE_MISSING, "BepInPlugin属性付きクラスがありません。")
        }
        val candidates = entry.typeDefinitions.filter {
            it.fullName in attributes && !it.isAbstract && !it.isInterface
        }
        if (candidates.isEmpty()) {
            return report(
                AumodEntrypointStatus.NO_CONCRETE_PLUGIN_CLASS,
                "abstract/interfaceではない具体的なBepInPluginクラスがありません。"
            )
        }
        val validMetadataCandidates = candidates.filter { candidate ->
            pluginMetadataResult(entry, candidate) == PluginMetadataResult.VALID
        }
        val unknownMetadata = candidates.any {
            pluginMetadataResult(entry, it) == PluginMetadataResult.UNKNOWN
        }
        if (validMetadataCandidates.isEmpty()) {
            return if (unknownMetadata) {
                report(
                    AumodEntrypointStatus.BEPINPLUGIN_METADATA_UNKNOWN,
                    "BepInPlugin属性のGUID・Name・Versionを確認できません。"
                )
            } else {
                report(
                    AumodEntrypointStatus.BEPINPLUGIN_METADATA_INVALID,
                    "BepInPlugin属性のGUIDまたはVersionがChainloaderの条件を満たしていません。"
                )
            }
        }
        val instantiableCandidates = validMetadataCandidates.filter(::hasPublicParameterlessConstructor)
        if (instantiableCandidates.isEmpty()) {
            return report(
                AumodEntrypointStatus.PLUGIN_CONSTRUCTOR_NOT_FOUND,
                "public引数なしコンストラクターがありません。"
            )
        }
        val all = listOf(entry) + managedLibraries
        val processCompatibleCandidates = mutableListOf<AssemblyTypeDefinitionEvidence>()
        var processFilterUnknown = false
        instantiableCandidates.forEach { candidate ->
            when (processFilterResult(entry, candidate, all)) {
                PluginProcessResult.MATCH, PluginProcessResult.NOT_SPECIFIED ->
                    processCompatibleCandidates += candidate
                PluginProcessResult.MISMATCH -> Unit
                PluginProcessResult.UNKNOWN -> processFilterUnknown = true
            }
        }
        if (processCompatibleCandidates.isEmpty()) {
            return if (processFilterUnknown) {
                report(
                    AumodEntrypointStatus.PROCESS_FILTER_UNKNOWN,
                    "BepInProcess属性を完全に読み取れません。"
                )
            } else {
                report(
                    AumodEntrypointStatus.PROCESS_FILTER_MISMATCH,
                    "Among Us向けのBepInProcessフィルターがありません。"
                )
            }
        }
        val loadVerifiedCandidates = mutableListOf<AssemblyTypeDefinitionEvidence>()
        var loadUnknown = false
        processCompatibleCandidates.forEach { candidate ->
            when (findConcreteLoadImplementation(entry, candidate, all, mutableSetOf(), 0)) {
                PluginLoadResult.FOUND -> loadVerifiedCandidates += candidate
                PluginLoadResult.UNKNOWN -> loadUnknown = true
                PluginLoadResult.MISSING -> Unit
            }
        }
        if (loadVerifiedCandidates.isEmpty()) {
            return if (loadUnknown) {
                report(
                    AumodEntrypointStatus.PLUGIN_LOAD_OVERRIDE_UNKNOWN,
                    "BasePlugin.Load()に対応する実装を解決できませんでした。"
                )
            } else {
                report(
                    AumodEntrypointStatus.PLUGIN_LOAD_OVERRIDE_MISSING,
                    "BepInEx BasePlugin.Load()を実装するpublic instance virtual overrideがありません。"
                )
            }
        }
        val verified = mutableListOf<String>()
        var unknown = false
        loadVerifiedCandidates.forEach { candidate ->
            when (inheritsBasePlugin(entry, candidate, all, mutableSetOf(), 0)) {
                InheritanceResult.YES -> verified += candidate.fullName
                InheritanceResult.UNKNOWN -> unknown = true
                InheritanceResult.NO -> Unit
            }
        }
        return when {
            verified.isNotEmpty() -> report(
                AumodEntrypointStatus.VERIFIED_BEPINEX_IL2CPP_PLUGIN,
                "BepInPlugin属性付きの具体クラスがBepInEx.Unity.IL2CPP.BasePluginを継承しています。",
                verified.distinct()
            )
            unknown -> report(
                AumodEntrypointStatus.BASE_TYPE_CHAIN_UNKNOWN,
                "BasePluginまでの継承経路を解決できませんでした。"
            )
            else -> report(
                AumodEntrypointStatus.NOT_BEPINEX_IL2CPP_PLUGIN,
                "クラスの継承経路がBepInEx.Unity.IL2CPP.BasePluginに到達しません。"
            )
        }
    }

    private fun pluginMetadataResult(
        assembly: ManagedAssemblyMetadataEvidence,
        type: AssemblyTypeDefinitionEvidence
    ): PluginMetadataResult {
        val attributes = assembly.bepInPluginAttributes.filter { it.typeFullName == type.fullName }
        if (attributes.size != 1) return PluginMetadataResult.UNKNOWN
        val attribute = attributes.single()
        if (!attribute.argumentsDecoded) return PluginMetadataResult.UNKNOWN
        val guid = attribute.guid
        val name = attribute.name
        val version = attribute.version
        if (guid.isNullOrEmpty() || !pluginGuidPattern.matches(guid) ||
            name == null || version.isNullOrEmpty() ||
            (!pluginSemanticVersionPattern.matches(version) && !pluginLegacyVersionPattern.matches(version))
        ) return PluginMetadataResult.INVALID
        return PluginMetadataResult.VALID
    }

    /**
     * IL2CPPChainloader.LoadPlugin uses Activator.CreateInstance(type), which
     * requires a public parameterless instance constructor.
     */
    private fun hasPublicParameterlessConstructor(type: AssemblyTypeDefinitionEvidence): Boolean =
        type.methods.any { method ->
            method.name == ".ctor" &&
                method.isPublic &&
                !method.isStatic &&
                method.normalizedSignature?.substringAfter(";parameters=", missingDelimiterValue = "") == "]"
        }

    /**
     * BepInEx MetadataHelper resolves BepInProcess with inheritance enabled.
     * Mirror that base-type walk so the entrypoint is not accepted when Chainloader
     * would discard it for a different process name.
     */
    private fun processFilterResult(
        entryAssembly: ManagedAssemblyMetadataEvidence,
        entryType: AssemblyTypeDefinitionEvidence,
        assemblies: List<ManagedAssemblyMetadataEvidence>
    ): PluginProcessResult {
        val filters = mutableListOf<String>()
        val visited = mutableSetOf<String>()
        var currentAssembly = entryAssembly
        var currentType = entryType

        repeat(32) {
            val identity = (currentAssembly.assemblyName.orEmpty() + "!" + currentType.fullName)
                .lowercase(Locale.ROOT)
            if (!visited.add(identity)) return PluginProcessResult.UNKNOWN

            val attributes = currentAssembly.bepInProcessAttributes
                .filter { it.typeFullName == currentType.fullName }
            if (attributes.any { !it.argumentsDecoded || it.processName.isNullOrBlank() }) {
                return PluginProcessResult.UNKNOWN
            }
            filters += attributes.mapNotNull { it.processName }

            val baseName = currentType.baseTypeFullName ?: return if (currentType.baseTypeIsUnknown) {
                PluginProcessResult.UNKNOWN
            } else {
                if (filters.isEmpty()) PluginProcessResult.NOT_SPECIFIED
                else if (filters.any(FusionCoreBepInProcessIdentity::matches)) PluginProcessResult.MATCH
                else PluginProcessResult.MISMATCH
            }
            val baseAssembly = currentType.baseTypeAssemblyName
            if (baseName == BASE_PLUGIN_TYPE &&
                baseAssembly.equals(BASE_PLUGIN_ASSEMBLY, ignoreCase = true)
            ) {
                return if (filters.isEmpty()) PluginProcessResult.NOT_SPECIFIED
                else if (filters.any(FusionCoreBepInProcessIdentity::matches)) PluginProcessResult.MATCH
                else PluginProcessResult.MISMATCH
            }
            if (baseName == "System.Object" || baseName == "System.ValueType" || baseName == "System.Enum") {
                return if (filters.isEmpty()) PluginProcessResult.NOT_SPECIFIED
                else if (filters.any(FusionCoreBepInProcessIdentity::matches)) PluginProcessResult.MATCH
                else PluginProcessResult.MISMATCH
            }

            val owner = if (baseAssembly.isNullOrBlank() ||
                baseAssembly.equals(currentAssembly.assemblyName, ignoreCase = true)
            ) {
                currentAssembly
            } else {
                assemblies.singleOrNull {
                    it.assemblyName.equals(baseAssembly, ignoreCase = true)
                } ?: return PluginProcessResult.UNKNOWN
            }
            val parent = owner.typeDefinitions.singleOrNull { it.fullName == baseName }
                ?: return PluginProcessResult.UNKNOWN
            currentAssembly = owner
            currentType = parent
        }
        return PluginProcessResult.UNKNOWN
    }

    /**
     * BepInEx.Unity.IL2CPP.BasePlugin declares public abstract void Load().
     * A concrete plugin must provide a public instance virtual override (not new-slot)
     * somewhere between the plugin type and BasePlugin. Intermediate base types may be
     * supplied by managed-library assemblies in this AUMOD package.
     */
    private fun findConcreteLoadImplementation(
        currentAssembly: ManagedAssemblyMetadataEvidence,
        currentType: AssemblyTypeDefinitionEvidence,
        assemblies: List<ManagedAssemblyMetadataEvidence>,
        visited: MutableSet<String>,
        depth: Int
    ): PluginLoadResult {
        if (depth > 32) return PluginLoadResult.UNKNOWN
        val identity = (currentAssembly.assemblyName.orEmpty() + "!" + currentType.fullName)
            .lowercase(Locale.ROOT)
        if (!visited.add(identity)) return PluginLoadResult.UNKNOWN

        val loadMethods = currentType.methods.filter { it.name == "Load" }
        if (loadMethods.any { method ->
                method.normalizedSignature == BASE_PLUGIN_LOAD_SIGNATURE &&
                    method.isPublic && !method.isStatic && !method.isAbstract &&
                    method.isVirtual && !method.isNewSlot
            }
        ) return PluginLoadResult.FOUND
        if (loadMethods.any { method ->
                method.normalizedSignature == BASE_PLUGIN_LOAD_SIGNATURE &&
                    method.isAbstract && method.isVirtual && !method.isNewSlot
            }
        ) return PluginLoadResult.MISSING
        if (loadMethods.any { it.normalizedSignature == null }) return PluginLoadResult.UNKNOWN

        val baseName = currentType.baseTypeFullName ?: return if (currentType.baseTypeIsUnknown) {
            PluginLoadResult.UNKNOWN
        } else {
            PluginLoadResult.MISSING
        }
        val baseAssembly = currentType.baseTypeAssemblyName
        if (baseName == BASE_PLUGIN_TYPE &&
            baseAssembly.equals(BASE_PLUGIN_ASSEMBLY, ignoreCase = true)
        ) return PluginLoadResult.MISSING
        if (baseName == "System.Object" || baseName == "System.ValueType" || baseName == "System.Enum") {
            return PluginLoadResult.MISSING
        }

        val owner = if (baseAssembly.isNullOrBlank() ||
            baseAssembly.equals(currentAssembly.assemblyName, ignoreCase = true)
        ) {
            currentAssembly
        } else {
            assemblies.singleOrNull {
                it.assemblyName.equals(baseAssembly, ignoreCase = true)
            } ?: return PluginLoadResult.UNKNOWN
        }
        val parent = owner.typeDefinitions.singleOrNull { it.fullName == baseName }
            ?: return PluginLoadResult.UNKNOWN
        return findConcreteLoadImplementation(owner, parent, assemblies, visited, depth + 1)
    }

    private fun inheritsBasePlugin(
        currentAssembly: ManagedAssemblyMetadataEvidence,
        currentType: AssemblyTypeDefinitionEvidence,
        assemblies: List<ManagedAssemblyMetadataEvidence>,
        visited: MutableSet<String>,
        depth: Int
    ): InheritanceResult {
        if (depth > 32) return InheritanceResult.UNKNOWN
        val currentIdentity = (currentAssembly.assemblyName.orEmpty() + "!" + currentType.fullName)
            .lowercase(Locale.ROOT)
        if (!visited.add(currentIdentity)) return InheritanceResult.UNKNOWN

        val baseName = currentType.baseTypeFullName ?: return if (currentType.baseTypeIsUnknown) {
            InheritanceResult.UNKNOWN
        } else {
            InheritanceResult.NO // A TypeDef with a null Extends column has no base class.
        }
        val baseAssembly = currentType.baseTypeAssemblyName
        if (baseName == BASE_PLUGIN_TYPE &&
            baseAssembly.equals(BASE_PLUGIN_ASSEMBLY, ignoreCase = true)
        ) return InheritanceResult.YES
        if (baseName == "System.Object" || baseName == "System.ValueType" || baseName == "System.Enum") {
            return InheritanceResult.NO
        }

        val owner = if (baseAssembly.isNullOrBlank() ||
            baseAssembly.equals(currentAssembly.assemblyName, ignoreCase = true)
        ) {
            currentAssembly
        } else {
            assemblies.singleOrNull {
                it.assemblyName.equals(baseAssembly, ignoreCase = true)
            } ?: return InheritanceResult.UNKNOWN
        }
        val parent = owner.typeDefinitions.singleOrNull { it.fullName == baseName }
            ?: return InheritanceResult.UNKNOWN
        return inheritsBasePlugin(owner, parent, assemblies, visited, depth + 1)
    }

    private fun report(
        status: AumodEntrypointStatus,
        details: String,
        pluginTypes: List<String> = emptyList()
    ) = AumodBepInExEntrypointReport(status, pluginTypes.take(32), details)
}
