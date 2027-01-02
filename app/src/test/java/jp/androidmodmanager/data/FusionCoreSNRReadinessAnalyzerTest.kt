package jp.androidmodmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FusionCoreSNRReadinessAnalyzerTest {
    @Test
    fun reportsStaticPassWithoutClaimingRuntimeSuccess() {
        val report = FusionCoreSNRReadinessAnalyzer.analyze(
            runtimeAssemblies = requiredRuntime(),
            pluginAssemblies = listOf(snrPlugin()),
            dependencyFindings = emptyList(),
            apiFindings = emptyList(),
            uninspectedFiles = emptyList(),
            scanTruncated = false
        )

        assertNotNull(report)
        assertTrue(report!!.staticChecksPassed)
        assertEquals(0, report.pinvokeMethodCount)
        assertTrue(report.details.contains(".NETCoreApp,Version=v6.0"))
        assertTrue(report.notes.any { it.contains("実機起動") })
    }

    @Test
    fun pInvokeMethodPreventsStaticPass() {
        val report = FusionCoreSNRReadinessAnalyzer.analyze(
            runtimeAssemblies = requiredRuntime(),
            pluginAssemblies = listOf(snrPlugin(pinvokeCount = 1)),
            dependencyFindings = emptyList(),
            apiFindings = emptyList(),
            uninspectedFiles = emptyList(),
            scanTruncated = false
        )

        assertNotNull(report)
        assertFalse(report!!.staticChecksPassed)
        assertTrue(report.status.contains("P/Invoke"))
        assertEquals(1, report.pinvokeMethodCount)
    }

    @Test
    fun missingFusionCoreEntryAssemblyIsReportedAsUnconfirmed() {
        val runtime = requiredRuntime().filterNot { it.name == "BepInEx.Unity.IL2CPP" }
        val report = FusionCoreSNRReadinessAnalyzer.analyze(
            runtimeAssemblies = runtime,
            pluginAssemblies = listOf(snrPlugin()),
            dependencyFindings = emptyList(),
            apiFindings = emptyList(),
            uninspectedFiles = emptyList(),
            scanTruncated = false
        )

        assertNotNull(report)
        assertFalse(report!!.staticChecksPassed)
        assertTrue(report.missingRuntimeAssemblies.contains("BepInEx.Unity.IL2CPP"))
    }

    @Test
    fun incompleteMetadataDoesNotProduceStaticPass() {
        val report = FusionCoreSNRReadinessAnalyzer.analyze(
            runtimeAssemblies = requiredRuntime(),
            pluginAssemblies = listOf(snrPlugin(pinvokeCount = null, complete = false)),
            dependencyFindings = emptyList(),
            apiFindings = emptyList(),
            uninspectedFiles = emptyList(),
            scanTruncated = false
        )

        assertNotNull(report)
        assertFalse(report!!.staticChecksPassed)
        assertNull(report.pinvokeMethodCount)
    }

    @Test
    fun unrelatedPluginDoesNotProduceSNRReport() {
        val plugin = snrPlugin().copy(
            fileName = "OtherMod.dll",
            relativePath = "plugins/OtherMod/OtherMod.dll",
            assemblyName = "OtherMod"
        )
        val report = FusionCoreSNRReadinessAnalyzer.analyze(
            runtimeAssemblies = requiredRuntime(),
            pluginAssemblies = listOf(plugin),
            dependencyFindings = emptyList(),
            apiFindings = emptyList(),
            uninspectedFiles = emptyList(),
            scanTruncated = false
        )

        assertNull(report)
    }

    private fun snrPlugin(
        pinvokeCount: Int? = 0,
        complete: Boolean = true
    ) = FusionCorePluginAssembly(
        fileName = "SuperNewRoles.dll",
        relativePath = "BepInEx/plugins/SNR/SuperNewRoles.dll",
        assemblyName = "SuperNewRoles",
        assemblyVersion = "3.3.1.0",
        references = emptyList(),
        metadataParsed = true,
        apiSurfaceComplete = complete,
        targetFrameworkMonikers = listOf(".NETCoreApp,Version=v6.0"),
        pinvokeMethodCount = pinvokeCount
    )

    private fun requiredRuntime() = listOf(
        "BepInEx.Unity.IL2CPP",
        "BepInEx.Core",
        "0Harmony",
        "Il2CppInterop.Runtime"
    ).mapIndexed { index, name ->
        FusionCoreAssemblyIdentity(
            name = name,
            version = "1.0.0.0",
            relativePath = "BepInEx/core/$name.dll",
            isPlugin = false
        )
    }
}
