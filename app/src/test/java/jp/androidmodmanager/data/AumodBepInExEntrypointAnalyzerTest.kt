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
        assertEquals(AumodEntrypointStatus.VERIFIED_BEPINEX_IL2CPP_PLUGIN, report.status)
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
        assertEquals(AumodEntrypointStatus.VERIFIED_BEPINEX_IL2CPP_PLUGIN, report.status)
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
        val report = AumodBepInExEntrypointAnalyzer.analyzeMetadata(
            metadata(
                "SampleMod",
                type = type("Plugin", "MelonLoader.MelonMod", "MelonLoader"),
                attributed = listOf("Plugin")
            )
        )
        assertEquals(AumodEntrypointStatus.NOT_BEPINEX_IL2CPP_PLUGIN, report.status)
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
        assertEquals(AumodEntrypointStatus.BASE_TYPE_CHAIN_UNKNOWN, report.status)

        val missingLibrary = type("Plugin", "SharedLib.CustomBase", "SharedLib")
        val missing = AumodBepInExEntrypointAnalyzer.analyzeMetadata(
            metadata("SampleMod", missingLibrary, listOf("Plugin"))
        )
        assertEquals(AumodEntrypointStatus.BASE_TYPE_CHAIN_UNKNOWN, missing.status)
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
        bepInPluginAttributedTypeNames = attributed
    )

    private fun type(
        name: String,
        base: String? = null,
        baseAssembly: String? = null,
        isAbstract: Boolean = false,
        isInterface: Boolean = false,
        baseTypeIsUnknown: Boolean = false
    ) = AssemblyTypeDefinitionEvidence(
        fullName = name,
        methodNames = listOf("Load"),
        fieldNames = emptyList(),
        baseTypeFullName = base,
        baseTypeAssemblyName = baseAssembly,
        isAbstract = isAbstract,
        isInterface = isInterface,
        baseTypeIsUnknown = baseTypeIsUnknown
    )
}
