package jp.androidmodmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FusionCoreCoexistenceAnalyzerTest {
    private fun mod(
        id: String,
        name: String = id,
        version: String = "1.0.0",
        loader: String = "BepInEx",
        dependencies: String = "[]",
        conflicts: List<String> = emptyList(),
        dllNames: List<String> = emptyList(),
        gameVersion: String? = "2026.1"
    ) = FusionCoreModSnapshot(
        modId = id,
        modName = name,
        version = version,
        gameVersion = gameVersion,
        loader = loader,
        dependenciesJson = dependencies,
        conflicts = conflicts,
        dllNames = dllNames
    )

    @Test
    fun twoDifferentModsCanCoexistWithoutDeclaredConflict() {
        val result = FusionCoreCoexistenceAnalyzer.inspect(
            incoming = mod("ren.mod.alpha"),
            installed = listOf(mod("ren.mod.beta")),
            installedGameVersion = "2026.1"
        )
        assertEquals(1, result.inspectedManagedModCount)
        assertFalse(result.issues.any { it.level == DiagnosticLevel.BLOCKING })
    }

    @Test
    fun newModDeclaredConflictBlocksCoexistence() {
        val result = FusionCoreCoexistenceAnalyzer.inspect(
            incoming = mod("ren.mod.alpha", conflicts = listOf("ren.mod.beta")),
            installed = listOf(mod("ren.mod.beta"))
        )
        assertTrue(result.issues.any { it.title == "MOD同士の明示的な競合を検出" && it.level == DiagnosticLevel.BLOCKING })
    }

    @Test
    fun alreadyInstalledModDeclaredConflictBlocksCoexistence() {
        val result = FusionCoreCoexistenceAnalyzer.inspect(
            incoming = mod("ren.mod.alpha"),
            installed = listOf(mod("ren.mod.beta", conflicts = listOf("ren.mod.alpha")))
        )
        assertTrue(result.issues.any { it.title == "MOD同士の明示的な競合を検出" && it.level == DiagnosticLevel.BLOCKING })
    }

    @Test
    fun duplicateModIdBlocksCoexistenceEvenWithDifferentVersion() {
        val result = FusionCoreCoexistenceAnalyzer.inspect(
            incoming = mod("ren.mod.alpha", version = "2.0.0"),
            installed = listOf(mod("REN.MOD.ALPHA", version = "1.0.0"))
        )
        assertTrue(result.issues.any { it.title == "同じMOD IDがすでに導入されています" })
    }

    @Test
    fun differentLoaderFamiliesCannotBeMixed() {
        val result = FusionCoreCoexistenceAnalyzer.inspect(
            incoming = mod("alpha", loader = "BepInEx Fusion"),
            installed = listOf(mod("beta", loader = "MelonLoader"))
        )
        assertTrue(result.issues.any { it.title == "ローダーの組み合わせが競合" })
    }

    @Test
    fun sameDllFileNameIsWarningNotAutomaticBlock() {
        val result = FusionCoreCoexistenceAnalyzer.inspect(
            incoming = mod("alpha", dllNames = listOf("Plugin.dll")),
            installed = listOf(mod("beta", dllNames = listOf("Plugin.dll")))
        )
        assertFalse(result.issues.any { it.level == DiagnosticLevel.BLOCKING })
        assertTrue(result.issues.any { it.title == "同名DLLを検出" && it.level == DiagnosticLevel.WARNING })
    }

    @Test
    fun aumodDeclaredManagedAssembliesAreIncludedInDllCollisionChecks() {
        val metadata = ModMetadata(
            fileId = "incoming",
            analyzedAt = 1L,
            detectedFormat = "AUMOD Android MOD package",
            modName = "Incoming AUMOD",
            version = "1.0.0",
            author = "Test",
            gameVersion = "2026.1",
            loader = "BepInEx Fusion",
            architecture = "arm64-v8a",
            managedAssembly = true,
            manifestPath = "aumod.json",
            detectedComponents = "AUMOD entrypoint: payload/Plugin.dll\n" +
                "AUMOD managed-library: libraries/SharedCore.dll",
            warnings = "",
            modId = "incoming.mod",
            dependenciesJson = "[]"
        )
        val incoming = FusionCoreModSnapshot.fromMetadata(metadata)
        val result = FusionCoreCoexistenceAnalyzer.inspect(
            incoming = incoming,
            installed = listOf(mod("existing.mod", dllNames = listOf("SharedCore.dll")))
        )

        assertEquals(listOf("Plugin.dll", "SharedCore.dll"), incoming.dllNames)
        assertTrue(result.issues.any {
            it.title == "同名DLLを検出" &&
                it.evidence?.contains("sharedcore.dll", ignoreCase = true) == true
        })
    }

    @Test
    fun requiredDependencyVersionMismatchBlocksCoexistence() {
        val result = FusionCoreCoexistenceAnalyzer.inspect(
            incoming = mod("alpha", dependencies = """[{"name":"corelib","version":">=2.0.0"}]"""),
            installed = listOf(mod("corelib", version = "1.5.0"))
        )
        assertTrue(result.issues.any { it.title == "必須依存MODのバージョンが競合" })
    }

    @Test
    fun optionalDependencyVersionMismatchWarnsButDoesNotBlock() {
        val result = FusionCoreCoexistenceAnalyzer.inspect(
            incoming = mod(
                "alpha",
                dependencies = """[{"name":"optional-core","version":">=2.0.0","optional":true}]"""
            ),
            installed = listOf(mod("optional-core", version = "1.5.0"))
        )

        assertTrue(result.issues.any {
            it.title == "任意依存MODのバージョンが不一致" && it.level == DiagnosticLevel.WARNING
        })
        assertFalse(result.issues.any { it.level == DiagnosticLevel.BLOCKING })
    }

    @Test
    fun missingDependencyIsUnknownAndDoesNotBlock() {
        val result = FusionCoreCoexistenceAnalyzer.inspect(
            incoming = mod("alpha", dependencies = """[{"name":"external-core","version":">=1.0.0"}]"""),
            installed = emptyList()
        )
        assertFalse(result.issues.any { it.level == DiagnosticLevel.BLOCKING })
        assertTrue(result.issues.any { it.title == "必須依存MODの確認が必要" })
    }

    @Test
    fun legacyOrManualModsRemainNonBlockingButAreReported() {
        val result = FusionCoreCoexistenceAnalyzer.inspect(
            incoming = mod("alpha"),
            installed = emptyList(),
            uninspectedManagedModCount = 1,
            untrackedExternalModCount = 2
        )
        assertFalse(result.issues.any { it.level == DiagnosticLevel.BLOCKING })
        assertEquals(1, result.uninspectedManagedModCount)
        assertEquals(2, result.untrackedExternalModCount)
    }

    @Test
    fun sameNameWithDifferentIdsIsWarningOnly() {
        val result = FusionCoreCoexistenceAnalyzer.inspect(
            incoming = mod("alpha", name = "Core"),
            installed = listOf(mod("beta", name = "Core"))
        )
        assertFalse(result.issues.any { it.level == DiagnosticLevel.BLOCKING })
        assertTrue(result.issues.any { it.title == "MOD名が重複しています" })
    }

    @Test
    fun unavailableExternalInventoryIsReportedAsUnknownNotZero() {
        val result = FusionCoreCoexistenceAnalyzer.inspect(
            incoming = mod("alpha"),
            installed = emptyList(),
            untrackedExternalModCount = null
        )
        assertEquals(null, result.untrackedExternalModCount)
        assertTrue(result.issues.any { it.title == "外部MODを確認できません" })
        assertFalse(result.issues.any { it.level == DiagnosticLevel.BLOCKING })
    }

}