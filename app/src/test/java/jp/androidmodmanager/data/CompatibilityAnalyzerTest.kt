package jp.androidmodmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompatibilityAnalyzerTest {
    private fun file(id: String, type: String = "JSON") = ImportedFile(
        id = id, displayName = "$id.$type", storedPath = "/not-used", mimeType = null,
        sizeBytes = 10, sha256 = "a".repeat(64), importedAt = 1, fileType = type
    )

    private fun metadata(
        id: String,
        name: String = id,
        game: String? = "2026.1",
        loader: String? = "TestLoader",
        dependencies: String = "[]",
        format: String = "JSON metadata",
        managed: Boolean? = null,
        components: String = "",
        stableId: String? = id
    ) = ModMetadata(
        fileId = id, analyzedAt = 1, detectedFormat = format, modName = name,
        version = "1.0.0", author = null, gameVersion = game, loader = loader,
        architecture = null, managedAssembly = managed, manifestPath = "manifest.json",
        detectedComponents = components, warnings = "", modId = stableId, dependenciesJson = dependencies
    )

    @Test fun differentStableIdsWithSameDisplayNameAreNotTreatedAsDuplicate() {
        val report = CompatibilityAnalyzer.assessProfile(
            listOf(file("one"), file("two")),
            listOf(
                metadata("one", name = "Shared Display Name", stableId = "org.example.one"),
                metadata("two", name = "Shared Display Name", stableId = "org.example.two")
            ),
            setOf("one", "two"),
            "2026.1"
        )
        assertFalse(report.issues.any { it.title == "MOD識別子の重複" })
        assertEquals(CompatibilityState.COMPATIBLE, report.state)
    }

    @Test fun sameStableIdBlocksEvenWhenDisplayNamesDiffer() {
        val report = CompatibilityAnalyzer.assessProfile(
            listOf(file("one"), file("two")),
            listOf(
                metadata("one", name = "First Name", stableId = "org.example.same"),
                metadata("two", name = "Second Name", stableId = "org.example.same")
            ),
            setOf("one", "two"),
            "2026.1"
        )
        assertTrue(report.issues.any { it.title == "MOD識別子の重複" })
        assertEquals(CompatibilityState.INCOMPATIBLE, report.state)
    }

    @Test fun displayNameIsUsedAsDuplicateFallbackOnlyWhenStableIdsAreMissing() {
        val report = CompatibilityAnalyzer.assessProfile(
            listOf(file("one"), file("two")),
            listOf(
                metadata("one", name = "Legacy Mod", stableId = null),
                metadata("two", name = "Legacy Mod", stableId = null)
            ),
            setOf("one", "two"),
            "2026.1"
        )
        assertTrue(report.issues.any { it.title == "MOD識別子の重複" })
    }

    @Test fun missingAnalysisIsUnknown() {
        val report = CompatibilityAnalyzer.assessProfile(listOf(file("a")), emptyList(), setOf("a"), "2026.1")
        assertEquals(CompatibilityState.UNKNOWN, report.state)
    }

    @Test fun windowsDllIsIncompatibleForAndroidRuntime() {
        val report = CompatibilityAnalyzer.assessProfile(
            listOf(file("a", "DLL")), listOf(metadata("a", format = "Windows PE / DLL", managed = false)), setOf("a"), "2026.1"
        )
        assertEquals(CompatibilityState.INCOMPATIBLE, report.state)
    }


    @Test fun managedDotNetDllNeedsAndroidBuildAndApprovalValidation() {
        val report = CompatibilityAnalyzer.assessProfile(
            listOf(file("a", "DLL")),
            listOf(metadata("a", format = "Windows PE / DLL", managed = true)),
            setOf("a"),
            "2026.1"
        )
        assertEquals(CompatibilityState.UNKNOWN, report.state)
    }

    @Test fun nativeWindowsDllInsideZipRemainsIncompatible() {
        val report = CompatibilityAnalyzer.assessProfile(
            listOf(file("a", "ZIP")),
            listOf(
                metadata(
                    "a",
                    format = "ZIP archive",
                    managed = true,
                    components = "DLL: plugin.dll\nNative PE DLL: plugin.dll"
                )
            ),
            setOf("a"),
            "2026.1"
        )
        assertEquals(CompatibilityState.INCOMPATIBLE, report.state)
    }

    @Test fun loaderConflictBlocksProfile() {
        val report = CompatibilityAnalyzer.assessProfile(
            listOf(file("a"), file("b")),
            listOf(metadata("a", loader = "LoaderA"), metadata("b", loader = "LoaderB")),
            setOf("a", "b"), "2026.1"
        )
        assertEquals(CompatibilityState.INCOMPATIBLE, report.state)
    }

    @Test fun missingRequiredDependencyBlocksProfile() {
        val report = CompatibilityAnalyzer.assessProfile(
            listOf(file("a")),
            listOf(metadata("a", dependencies = """[{"name":"CoreLib","version":">=1.2.0"}]""")),
            setOf("a"), "2026.1"
        )
        assertEquals(CompatibilityState.INCOMPATIBLE, report.state)
        assertEquals(1, report.unresolvedDependencyCount)
    }

    @Test fun optionalDependencyDoesNotBlock() {
        val report = CompatibilityAnalyzer.assessProfile(
            listOf(file("a")),
            listOf(metadata("a", dependencies = """[{"name":"OptionalLib","optional":true}]""")),
            setOf("a"), "2026.1"
        )
        assertEquals(CompatibilityState.COMPATIBLE, report.state)
    }

    @Test fun aumodIsIncludedInProfileDependencyResolution() {
        val report = CompatibilityAnalyzer.assessProfile(
            files = listOf(file("mobile-mod", "AUMOD"), file("shared-lib", "ZIP")),
            analyses = listOf(
                metadata(
                    "mobile-mod",
                    name = "Mobile MOD",
                    loader = "BepInEx Fusion",
                    dependencies = """[{"name":"shared-core","version":">=1.0.0"}]""",
                    format = "AUMOD Android MOD package",
                    managed = true,
                    components = "AUMOD format: v1 verified"
                ),
                metadata(
                    "shared-lib",
                    name = "Shared Core",
                    loader = "BepInEx Fusion",
                    format = "ZIP archive",
                    managed = true
                )
            ),
            selectedFileIds = setOf("mobile-mod"),
            installedGameVersion = "2026.1"
        )

        assertEquals(1, report.moduleCount)
        assertTrue(report.issues.any { it.title == "依存MODをプロファイルに追加できます" })
        assertTrue(report.issues.any { it.evidence == "shared-lib.ZIP" })
    }

    @Test fun verifiedAumodCanSatisfyAnotherProfilesDependency() {
        val report = CompatibilityAnalyzer.assessProfile(
            files = listOf(file("main-mod", "ZIP"), file("shared-core", "AUMOD")),
            analyses = listOf(
                metadata(
                    "main-mod",
                    name = "Main MOD",
                    loader = "BepInEx Fusion",
                    dependencies = """[{"name":"shared-core","version":">=1.0.0"}]""",
                    format = "ZIP archive"
                ),
                metadata(
                    "shared-core",
                    name = "Shared Core",
                    loader = "BepInEx Fusion",
                    format = "AUMOD Android MOD package",
                    managed = true,
                    components = "AUMOD format: v1 verified"
                )
            ),
            selectedFileIds = setOf("main-mod"),
            installedGameVersion = "2026.1"
        )

        assertTrue(report.issues.any { it.title == "依存MODをプロファイルに追加できます" })
        assertTrue(report.issues.any { it.evidence == "shared-core.AUMOD" })
    }

    @Test fun explicitGameVersionMismatchBlocksProfile() {
        val report = CompatibilityAnalyzer.assessProfile(
            listOf(file("a")), listOf(metadata("a", game = "2025.9")), setOf("a"), "2026.1"
        )
        assertEquals(CompatibilityState.INCOMPATIBLE, report.state)
    }
}
