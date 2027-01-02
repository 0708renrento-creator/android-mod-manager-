package jp.androidmodmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FusionCoreAssemblyCompatibilityAnalyzerTest {
    @Test
    fun exactAssemblyVersionIsResolved() {
        val runtime = listOf(identity("BepInEx.Unity.IL2CPP", "6.0.0.0", "core/BepInEx.Unity.IL2CPP.dll"))
        val plugins = listOf(plugin(
            "plugins/SNR/SuperNewRoles.dll",
            refs = listOf(reference("BepInEx.Unity.IL2CPP", "6.0.0.0"))
        ))

        val report = analyze(runtime, plugins)

        assertTrue(report.findings.isEmpty())
        assertEquals(1, report.referencesChecked)
    }

    @Test
    fun versionDifferenceIsReportedWithoutClaimingRuntimeFailure() {
        val runtime = listOf(identity("HarmonyX", "2.10.2.0", "core/HarmonyX.dll"))
        val plugins = listOf(plugin(
            "plugins/Example/Example.dll",
            refs = listOf(reference("HarmonyX", "2.9.0.0"))
        ))

        val report = analyze(runtime, plugins)

        assertEquals(1, report.findings.size)
        assertEquals(AssemblyDependencyFindingType.VERSION_MISMATCH, report.findings.single().type)
        assertEquals(listOf("2.10.2.0"), report.findings.single().availableVersions)
    }

    @Test
    fun dependencyNotFoundInSelectedFoldersIsReportedAsScopedEvidence() {
        val plugins = listOf(plugin(
            "plugins/Example/Example.dll",
            refs = listOf(reference("ThirdParty.Helper", "1.0.0.0"))
        ))

        val report = analyze(emptyList(), plugins)

        assertEquals(AssemblyDependencyFindingType.NOT_FOUND_IN_SCANNED_FOLDERS, report.findings.single().type)
        assertTrue(report.findings.single().note.contains("欠落確定ではありません"))
    }

    @Test
    fun frameworkReferencesAreNotMistakenForMissingFusionCoreFiles() {
        val plugins = listOf(plugin(
            "plugins/Example/Example.dll",
            refs = listOf(
                reference("System.Runtime", "6.0.0.0"),
                reference("System.Collections", "6.0.0.0"),
                reference("netstandard", "2.1.0.0")
            )
        ))

        val report = analyze(emptyList(), plugins)

        assertTrue(report.findings.isEmpty())
        assertEquals(0, report.referencesChecked)
    }

    @Test
    fun duplicateRuntimeAssemblyVersionsAreReported() {
        val runtime = listOf(
            identity("HarmonyX", "2.10.2.0", "core/HarmonyX.dll"),
            identity("HarmonyX", "2.11.0.0", "interop/HarmonyX.dll")
        )
        val plugins = listOf(plugin(
            "plugins/Example/Example.dll",
            refs = listOf(reference("HarmonyX", "2.10.2.0"))
        ))

        val report = analyze(runtime, plugins)

        assertEquals(AssemblyDependencyFindingType.DUPLICATE_ASSEMBLY_IDENTITY, report.findings.single().type)
        assertEquals(listOf("2.10.2.0", "2.11.0.0"), report.findings.single().availableVersions)
    }

    @Test
    fun oneInstalledPluginCanSatisfyAnotherPluginsReference() {
        val plugins = listOf(
            plugin("plugins/Main/Main.dll", refs = listOf(reference("Helper", "1.2.0.0"))),
            plugin("plugins/Helper/Helper.dll", name = "Helper", version = "1.2.0.0", refs = emptyList())
        )

        val report = analyze(emptyList(), plugins)

        assertTrue(report.findings.isEmpty())
    }

    @Test
    fun unparsedPluginDoesNotCreateFalseMissingDependencyFindings() {
        val plugins = listOf(
            FusionCorePluginAssembly(
                fileName = "Unknown.dll",
                relativePath = "plugins/Unknown.dll",
                assemblyName = null,
                assemblyVersion = null,
                references = emptyList(),
                metadataParsed = false
            )
        )

        val report = analyze(emptyList(), plugins)

        assertTrue(report.findings.isEmpty())
        assertEquals(0, report.pluginAssembliesParsed)
    }

    private fun analyze(
        runtime: List<FusionCoreAssemblyIdentity>,
        plugins: List<FusionCorePluginAssembly>
    ) = FusionCoreAssemblyCompatibilityAnalyzer.analyze(
        runtimeAssemblies = runtime,
        pluginAssemblies = plugins,
        runtimeDllsSeen = runtime.size,
        pluginDllsSeen = plugins.size,
        uninspectedFiles = emptyList(),
        searchedFolders = listOf("BepInEx/core", "BepInEx/interop", "BepInEx/plugins"),
        scanTruncated = false,
        scannedAt = 1L
    )

    private fun identity(name: String, version: String, path: String) =
        FusionCoreAssemblyIdentity(name, version, path, isPlugin = false)

    private fun plugin(
        path: String,
        name: String = path.substringAfterLast('/').substringBeforeLast('.'),
        version: String = "1.0.0.0",
        refs: List<AssemblyReferenceEvidence>
    ) = FusionCorePluginAssembly(
        fileName = path.substringAfterLast('/'),
        relativePath = path,
        assemblyName = name,
        assemblyVersion = version,
        references = refs,
        metadataParsed = true
    )

    private fun reference(name: String, version: String) =
        AssemblyReferenceEvidence(
            name = name,
            version = version,
            culture = "neutral",
            publicKeyOrToken = null,
            flags = 0L
        )
}
