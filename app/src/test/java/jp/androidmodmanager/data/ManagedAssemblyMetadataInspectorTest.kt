package jp.androidmodmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ManagedAssemblyMetadataInspectorTest {
    @Test
    fun extractsTargetFrameworkAndKnownBepInExReferences() {
        val bytes = ("metadata .NETCoreApp,Version=v6.0 " +
            "BepInEx.Unity.IL2CPP HarmonyX MonoMod.RuntimeDetour")
            .toByteArray(Charsets.UTF_8)
        val evidence = ManagedAssemblyMetadataInspector.inspect(bytes)
        assertEquals(listOf(".NETCoreApp,Version=v6.0"), evidence.targetFrameworkMonikers)
        assertEquals(
            listOf("BepInEx.Unity.IL2CPP", "HarmonyX", "MonoMod.RuntimeDetour"),
            evidence.referencedAssemblyNames
        )
    }

    @Test
    fun returnsEmptyEvidenceWhenNoKnownMetadataStringsExist() {
        val evidence = ManagedAssemblyMetadataInspector.inspect("ordinary data".toByteArray())
        assertTrue(evidence.targetFrameworkMonikers.isEmpty())
        assertTrue(evidence.referencedAssemblyNames.isEmpty())
    }

    @Test
    fun handlesEmptyInput() {
        val evidence = ManagedAssemblyMetadataInspector.inspect(ByteArray(0))
        assertTrue(evidence.targetFrameworkMonikers.isEmpty())
        assertTrue(evidence.referencedAssemblyNames.isEmpty())
    }
}
