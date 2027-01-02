package jp.androidmodmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AumodBepInExEntrypointAnalyzerTest {
    @Test
    fun acceptsConcreteClassWithPluginAttributeAndDirectBepInExIl2CppBase() {
        val entry = metadata(
            assemblyName = "SampleMod",
            type = type(
                "SamplePlugin",
                base = "BepInEx.Unity.IL2CPP.BasePlugin",
                baseAssembly = "BepInEx.Unity.IL2CPP"
            ),
            attributed = listOf("SamplePlugin")
        )
        val report = AumodBepInExEntrypointAnalyzer.analyzeMetadata(entry)
        assertEquals("status=${report.status}; details=${report.details}", AumodEntrypointStatus.VERIFIED_BEPINEX_IL2CPP_PLUGIN, report.status)
        assertEquals(listOf("SamplePlugin"), report.pluginTypes)
        assertTrue(report.isVerified)
    }

    @Test
    fun resolvesIndirectBaseTypeInsidePackagedManagedLibrary() {
        val entry = metadata(
            assemblyName = "SampleMod",
            type = type("SamplePlugin", base = "SampleShared.MobileBase", baseAssembly = "SampleShared"),
            attributed = listOf("SamplePlugin")
        )
        val library = metadata(
            assemblyName = "SampleShared",
            type = type(
                "SampleShared.MobileBase",
                base = "BepInEx.Unity.IL2CPP.BasePlugin",
                baseAssembly = "BepInEx.Unity.IL2CPP"
            ),
            attributed = emptyList()
        )
        val report = AumodBepInExEntrypointAnalyzer.analyzeMetadata(entry, listOf(library))
        assertEquals("status=${report.status}; details=${report.details}", AumodEntrypointStatus.VERIFIED_BEPINEX_IL2CPP_PLUGIN, report.status)
    }

    @Test
    fun rejectsMissingBepInPluginMetadata() {
        val report = AumodBepInExEntrypointAnalyzer.analyzeMetadata(
            metadata(
                assemblyName = "SampleMod",
                type = type("SamplePlugin", "BepInEx.Unity.IL2CPP.BasePlugin", "BepInEx.Unity.IL2CPP"),
                attributed = emptyList()
            )
        )
        assertEquals(AumodEntrypointStatus.BEPINPLUGIN_ATTRIBUTE_MISSING, report.status)
    }

    @Test
    fun acceptsNonPublicPluginTypeWhenItHasPublicParameterlessConstructor() {
        val plugin = type("InternalPlugin", "BepInEx.Unity.IL2CPP.BasePlugin", "BepInEx.Unity.IL2CPP")
            .copy(isPublic = false)
        val report = AumodBepInExEntrypointAnalyzer.analyzeMetadata(
            metadata("SampleMod", plugin, listOf("InternalPlugin"))
        )
        assertEquals(AumodEntrypointStatus.VERIFIED_BEPINEX_IL2CPP_PLUGIN, report.status)
    }

    @Test
    fun rejectsInvalidBepInPluginGuidAndVersion() {
        val validPlugin = type(
            "Plugin",
            "BepInEx.Unity.IL2CPP.BasePlugin",
            "BepInEx.Unity.IL2CPP"
        )
        val invalidGuid = metadata("SampleMod", validPlugin, listOf("Plugin")).copy(
            bepInPluginAttributes = listOf(
                BepInPluginAttributeEvidence("Plugin", "bad guid", "Sample Plugin", "1.0.0", true)
            )
        )
        assertEquals(
            AumodEntrypointStatus.BEPINPLUGIN_METADATA_INVALID,
            AumodBepInExEntrypointAnalyzer.analyzeMetadata(invalidGuid).status
        )

        val invalidVersion = metadata("SampleMod", validPlugin, listOf("Plugin")).copy(
            bepInPluginAttributes = listOf(
                BepInPluginAttributeEvidence("Plugin", "sample.plugin", "Sample Plugin", "not-a-version", true)
            )
        )
        assertEquals(
            AumodEntrypointStatus.BEPINPLUGIN_METADATA_INVALID,
            AumodBepInExEntrypointAnalyzer.analyzeMetadata(invalidVersion).status
        )
    }

    @Test
    fun acceptsBepInExSemanticVersionAndLegacySystemVersionFallbacks() {
        val plugin = type(
            "Plugin",
            "BepInEx.Unity.IL2CPP.BasePlugin",
            "BepInEx.Unity.IL2CPP"
        )
        val semver = metadata("SampleMod", plugin, listOf("Plugin")).copy(
            bepInPluginAttributes = listOf(
                BepInPluginAttributeEvidence(
                    "Plugin",
                    "sample.plugin",
                    "Sample Plugin",
                    "1.2.3-beta.1+build.7",
                    true
                )
            )
        )
        assertEquals(
            AumodEntrypointStatus.VERIFIED_BEPINEX_IL2CPP_PLUGIN,
            AumodBepInExEntrypointAnalyzer.analyzeMetadata(semver).status
        )

        val legacy = metadata("SampleMod", plugin, listOf("Plugin")).copy(
            bepInPluginAttributes = listOf(
                BepInPluginAttributeEvidence(
                    "Plugin",
                    "sample.plugin",
                    "Sample Plugin",
                    "01.02.003.0004",
                    true
                )
            )
        )
        assertEquals(
            AumodEntrypointStatus.VERIFIED_BEPINEX_IL2CPP_PLUGIN,
            AumodBepInExEntrypointAnalyzer.analyzeMetadata(legacy).status
        )
    }

    @Test
    fun treatsUndecodableBepInPluginConstructorArgumentsAsUnknown() {
        val validPlugin = type(
            "Plugin",
            "BepInEx.Unity.IL2CPP.BasePlugin",
            "BepInEx.Unity.IL2CPP"
        )
        val unknown = metadata("SampleMod", validPlugin, listOf("Plugin")).copy(
            bepInPluginAttributes = listOf(
                BepInPluginAttributeEvidence("Plugin", null, null, null, false)
            )
        )
        assertEquals(
            AumodEntrypointStatus.BEPINPLUGIN_METADATA_UNKNOWN,
            AumodBepInExEntrypointAnalyzer.analyzeMetadata(unknown).status
        )
    }

    @Test
    fun rejectsPluginWithoutLoadOverride() {
        val plugin = type(
            "Plugin",
            "BepInEx.Unity.IL2CPP.BasePlugin",
            "BepInEx.Unity.IL2CPP",
            hasLoadOverride = false
        )
        val report = AumodBepInExEntrypointAnalyzer.analyzeMetadata(
            metadata("SampleMod", plugin, listOf("Plugin"))
        )
        assertEquals(AumodEntrypointStatus.PLUGIN_LOAD_OVERRIDE_MISSING, report.status)
    }

    @Test
    fun rejectsAbstractStaticAndNonVirtualLoadMethods() {
        val invalidCases = listOf(
            type("AbstractLoad", "BepInEx.Unity.IL2CPP.BasePlugin", "BepInEx.Unity.IL2CPP", loadAbstract = true),
            type("StaticLoad", "BepInEx.Unity.IL2CPP.BasePlugin", "BepInEx.Unity.IL2CPP", loadStatic = true),
            type("NonVirtualLoad", "BepInEx.Unity.IL2CPP.BasePlugin", "BepInEx.Unity.IL2CPP", loadVirtual = false),
            type("NewSlotLoad", "BepInEx.Unity.IL2CPP.BasePlugin", "BepInEx.Unity.IL2CPP", loadNewSlot = true)
        )
        invalidCases.forEach { plugin ->
            val report = AumodBepInExEntrypointAnalyzer.analyzeMetadata(
                metadata("SampleMod", plugin, listOf(plugin.fullName))
            )
            assertEquals(plugin.fullName + ": " + report.details, AumodEntrypointStatus.PLUGIN_LOAD_OVERRIDE_MISSING, report.status)
        }
    }

    @Test
    fun resolvesLoadOverrideInheritedFromPackagedManagedLibrary() {
        val plugin = type(
            "SamplePlugin",
            base = "SampleShared.MobileBase",
            baseAssembly = "SampleShared",
            hasLoadOverride = false
        )
        val intermediate = type(
            "SampleShared.MobileBase",
            base = "BepInEx.Unity.IL2CPP.BasePlugin",
            baseAssembly = "BepInEx.Unity.IL2CPP",
            hasLoadOverride = true
        )
        val report = AumodBepInExEntrypointAnalyzer.analyzeMetadata(
            metadata("SampleMod", plugin, listOf("SamplePlugin")),
            listOf(metadata("SampleShared", intermediate, emptyList()))
        )
        assertEquals(AumodEntrypointStatus.VERIFIED_BEPINEX_IL2CPP_PLUGIN, report.status)
    }

    @Test
    fun treatsUndecodableLoadSignatureAsUnknown() {
        val plugin = type(
            "Plugin",
            "BepInEx.Unity.IL2CPP.BasePlugin",
            "BepInEx.Unity.IL2CPP",
            loadSignature = null
        )
        val report = AumodBepInExEntrypointAnalyzer.analyzeMetadata(
            metadata("SampleMod", plugin, listOf("Plugin"))
        )
        assertEquals(AumodEntrypointStatus.PLUGIN_LOAD_OVERRIDE_UNKNOWN, report.status)
    }

    @Test
    fun rejectsPluginWithoutPublicParameterlessConstructor() {
        val plugin = type(
            "Plugin",
            "BepInEx.Unity.IL2CPP.BasePlugin",
            "BepInEx.Unity.IL2CPP",
            hasPublicParameterlessConstructor = false
        )
        val report = AumodBepInExEntrypointAnalyzer.analyzeMetadata(
            metadata("SampleMod", plugin, listOf("Plugin"))
        )
        assertEquals(AumodEntrypointStatus.PLUGIN_CONSTRUCTOR_NOT_FOUND, report.status)
    }

    @Test
    fun rejectsAbstractAndInterfacePluginTypes() {
        val abstractType = type(
            "AbstractPlugin",
            "BepInEx.Unity.IL2CPP.BasePlugin",
            "BepInEx.Unity.IL2CPP",
            isAbstract = true
        )
        val interfaceType = type(
            "IPlugin",
            "BepInEx.Unity.IL2CPP.BasePlugin",
            "BepInEx.Unity.IL2CPP",
            isInterface = true
        )
        val report = AumodBepInExEntrypointAnalyzer.analyzeMetadata(
            metadata("SampleMod", listOf(abstractType, interfaceType), listOf("AbstractPlugin", "IPlugin"))
        )
        assertEquals(AumodEntrypointStatus.NO_CONCRETE_PLUGIN_CLASS, report.status)
    }

    @Test
    fun reportsDifferentLoaderBaseTypeAsIncompatible() {
        val entry = metadata(
            "SampleMod",
            type = type("Plugin", "MelonLoader.MelonMod", "MelonLoader"),
            attributed = listOf("Plugin")
        )
        val melonLoaderApi = metadata(
            "MelonLoader",
            type("MelonLoader.MelonMod", "System.Object", "System.Runtime"),
            attributed = emptyList()
        )
        val report = AumodBepInExEntrypointAnalyzer.analyzeMetadata(entry, listOf(melonLoaderApi))
        assertEquals("status=${report.status}; details=${report.details}", AumodEntrypointStatus.NOT_BEPINEX_IL2CPP_PLUGIN, report.status)
    }

    @Test
    fun keepsUnresolvedTypeSpecOrMissingLibraryAsUnknown() {
        val unresolvedSpec = type(
            "Plugin",
            base = null,
            baseAssembly = null,
            baseTypeIsUnknown = true
        )
        val report = AumodBepInExEntrypointAnalyzer.analyzeMetadata(
            metadata("SampleMod", unresolvedSpec, listOf("Plugin"))
        )
        // The resolver evaluates inherited BepInProcess metadata before the final
        // BasePlugin-chain classification. If the base type cannot be resolved,
        // the process filter is also unknown and must never be treated as a match.
        assertEquals(AumodEntrypointStatus.PROCESS_FILTER_UNKNOWN, report.status)

        val missingLibrary = type("Plugin", "SharedLib.CustomBase", "SharedLib")
        val missing = AumodBepInExEntrypointAnalyzer.analyzeMetadata(
            metadata("SampleMod", missingLibrary, listOf("Plugin"))
        )
        assertEquals(AumodEntrypointStatus.PROCESS_FILTER_UNKNOWN, missing.status)
    }

    @Test
    fun unknownAssemblySurfaceCannotBeAccepted() {
        val incomplete = metadata(
            "SampleMod",
            type("Plugin", "BepInEx.Unity.IL2CPP.BasePlugin", "BepInEx.Unity.IL2CPP"),
            listOf("Plugin"),
            complete = false
        )
        assertEquals(
            AumodEntrypointStatus.ENTRYPOINT_METADATA_UNKNOWN,
            AumodBepInExEntrypointAnalyzer.analyzeMetadata(incomplete).status
        )
    }

    private fun metadata(
        assemblyName: String,
        type: AssemblyTypeDefinitionEvidence,
        attributed: List<String>,
        complete: Boolean = true
    ) = metadata(assemblyName, listOf(type), attributed, complete)

    private fun metadata(
        assemblyName: String,
        types: List<AssemblyTypeDefinitionEvidence>,
        attributed: List<String>,
        complete: Boolean = true
    ) = ManagedAssemblyMetadataEvidence(
        targetFrameworkMonikers = listOf(".NETCoreApp,Version=v6.0"),
        referencedAssemblyNames = listOf("BepInEx.Core", "BepInEx.Unity.IL2CPP"),
        assemblyReferences = emptyList(),
        assemblyName = assemblyName,
        assemblyVersion = "1.0.0.0",
        metadataParsed = true,
        diagnostics = emptyList(),
        typeReferences = emptyList(),
        memberReferences = emptyList(),
        typeDefinitions = types,
        apiSurfaceComplete = complete,
        pinvokeMethodCount = 0,
        bepInPluginAttributedTypeNames = attributed,
        bepInPluginAttributes = attributed.map { typeName ->
            BepInPluginAttributeEvidence(
                typeFullName = typeName,
                guid = "sample.plugin",
                name = "Sample Plugin",
                version = "1.0.0",
                argumentsDecoded = true
            )
        }
    )

    private fun type(
        name: String,
        base: String? = null,
        baseAssembly: String? = null,
        isAbstract: Boolean = false,
        isInterface: Boolean = false,
        baseTypeIsUnknown: Boolean = false,
        hasPublicParameterlessConstructor: Boolean = true,
        hasLoadOverride: Boolean = true,
        loadSignature: String? = "method[cc=0;generic=0;hasThis=true;explicitThis=false;sentinel=false;return=void;parameters=]",
        loadAbstract: Boolean = false,
        loadStatic: Boolean = false,
        loadVirtual: Boolean = true,
        loadNewSlot: Boolean = false
    ) = AssemblyTypeDefinitionEvidence(
        fullName = name,
        methodNames = listOf("Load", ".ctor"),
        fieldNames = emptyList(),
        methods = buildList {
            if (hasPublicParameterlessConstructor) {
                add(
                    AssemblyMethodDefinitionEvidence(
                        name = ".ctor",
                        normalizedSignature = "method[cc=0;generic=0;hasThis=true;explicitThis=false;sentinel=false;return=void;parameters=]",
                        externallyVisible = true,
                        isPublic = true,
                        isStatic = false
                    )
                )
            }
            if (hasLoadOverride) {
                add(
                    AssemblyMethodDefinitionEvidence(
                        name = "Load",
                        normalizedSignature = loadSignature,
                        externallyVisible = true,
                        isPublic = true,
                        isStatic = loadStatic,
                        isAbstract = loadAbstract,
                        isVirtual = loadVirtual,
                        isNewSlot = loadNewSlot
                    )
                )
            }
        },
        fields = emptyList(),
        baseTypeFullName = base,
        baseTypeAssemblyName = baseAssembly,
        isAbstract = isAbstract,
        isInterface = isInterface,
        baseTypeIsUnknown = baseTypeIsUnknown,
        isPublic = true
    )
}
