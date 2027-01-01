package jp.androidmodmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompatibilityDependencyResolverTest {
    private fun file(id: String, type: String = "ZIP") = ImportedFile(
        id = id,
        displayName = "$id.$type",
        storedPath = "/not-used",
        mimeType = null,
        sizeBytes = 10,
        sha256 = id.padEnd(64, 'a').take(64),
        importedAt = 1,
        fileType = type
    )

    private fun metadata(
        fileId: String,
        modId: String = fileId,
        name: String = fileId,
        version: String? = "1.5.0",
        dependencies: String = "[]",
        gameVersion: String? = "2026.1",
        loader: String? = "TestLoader",
        detectedComponents: String = ""
    ) = ModMetadata(
        fileId = fileId,
        analyzedAt = 1,
        detectedFormat = "ZIP manifest",
        modName = name,
        version = version,
        author = null,
        gameVersion = gameVersion,
        loader = loader,
        architecture = null,
        managedAssembly = null,
        manifestPath = "manifest.json",
        detectedComponents = detectedComponents,
        warnings = "",
        modId = modId,
        dependenciesJson = dependencies
    )

    private fun assess(
        files: List<ImportedFile>,
        metadata: List<ModMetadata>,
        selected: Set<String> = setOf("app")
    ) = CompatibilityAnalyzer.assessProfile(files, metadata, selected, "2026.1")

    @Test
    fun offersOnlyLocallyAvailableRequiredDependency() {
        val files = listOf(file("app"), file("core"))
        val analyses = listOf(
            metadata("app", name = "MainMod", dependencies = """[{"name":"core-id","version":"^1.2.0"}]"""),
            metadata("core", modId = "core-id", name = "CoreLib", version = "1.5.0")
        )

        val report = assess(files, analyses)

        assertEquals(CompatibilityState.INCOMPATIBLE, report.state)
        assertEquals(listOf("core"), report.dependencySuggestions.map { it.fileId })
        assertEquals(1, report.unresolvedDependencyCount)
        assertTrue(report.issues.any { it.title == "依存MODをプロファイルに追加できます" })
    }

    @Test
    fun recursivelyFindsTransitiveDependencies() {
        val files = listOf(file("app"), file("core"), file("base"))
        val analyses = listOf(
            metadata("app", dependencies = """[{"name":"core"}]"""),
            metadata("core", dependencies = """[{"name":"base"}]"""),
            metadata("base")
        )

        val report = assess(files, analyses)

        assertEquals(setOf("core", "base"), report.dependencySuggestions.map { it.fileId }.toSet())
        assertEquals(2, report.dependencyCount)
        assertEquals(CompatibilityState.INCOMPATIBLE, report.state)
    }

    @Test
    fun missingDependencyIsNotSuggestedOrSilentlyIgnored() {
        val report = assess(
            listOf(file("app")),
            listOf(metadata("app", dependencies = """[{"name":"not-installed"}]"""))
        )

        assertTrue(report.dependencySuggestions.isEmpty())
        assertEquals(1, report.unresolvedDependencyCount)
        assertTrue(report.issues.any { it.title == "必須依存MODが見つかりません" })
        assertEquals(CompatibilityState.INCOMPATIBLE, report.state)
    }

    @Test
    fun ambiguousLocalCandidatesAreNotAutomaticallyChosen() {
        val files = listOf(file("app"), file("core-a"), file("core-b"))
        val analyses = listOf(
            metadata("app", dependencies = """[{"name":"shared-core"}]"""),
            metadata("core-a", modId = "shared-core", version = "1.5.0"),
            metadata("core-b", modId = "shared-core", version = "1.6.0")
        )

        val report = assess(files, analyses)

        assertTrue(report.dependencySuggestions.isEmpty())
        assertTrue(report.issues.any { it.title == "依存MODの候補が複数あります" })
    }

    @Test
    fun circularDependenciesDoNotLoopAndDeduplicateSuggestions() {
        val files = listOf(file("app"), file("core"))
        val analyses = listOf(
            metadata("app", dependencies = """[{"name":"core"}]"""),
            metadata("core", dependencies = """[{"name":"app"}]""")
        )

        val report = assess(files, analyses)

        assertEquals(listOf("core"), report.dependencySuggestions.map { it.fileId })
        assertEquals(2, report.dependencyCount)
    }

    @Test
    fun optionalDependenciesDoNotBlockOrGetAutoSuggested() {
        val report = assess(
            listOf(file("app"), file("optional")),
            listOf(
                metadata("app", dependencies = """[{"name":"optional","optional":true}]"""),
                metadata("optional")
            )
        )

        assertTrue(report.dependencySuggestions.isEmpty())
        assertEquals(CompatibilityState.COMPATIBLE, report.state)
    }


    @Test
    fun knownGameVersionMismatchIsNotSuggested() {
        val report = assess(
            listOf(file("app"), file("core")),
            listOf(
                metadata("app", dependencies = """[{"name":"core"}]"""),
                metadata("core", gameVersion = "2025.9")
            )
        )

        assertTrue(report.dependencySuggestions.isEmpty())
        assertTrue(report.issues.any { it.title == "依存MODのゲーム版不一致" })
    }

    @Test
    fun conflictingLoaderIsNotSuggested() {
        val report = assess(
            listOf(file("app"), file("core")),
            listOf(
                metadata("app", dependencies = """[{"name":"core"}]"""),
                metadata("core", loader = "OtherLoader")
            )
        )

        assertTrue(report.dependencySuggestions.isEmpty())
        assertTrue(report.issues.any { it.title == "依存MODのローダー不一致" })
    }

    @Test
    fun windowsDllInsideZipIsNotSuggestedAsAndroidDependency() {
        val report = assess(
            listOf(file("app"), file("core")),
            listOf(
                metadata("app", dependencies = """[{"name":"core"}]"""),
                metadata("core", detectedComponents = "contains core.dll")
            )
        )

        assertTrue(report.dependencySuggestions.isEmpty())
        assertTrue(report.issues.any { it.title == "必須依存MODが見つかりません" })
    }

    @Test
    fun supportsCaretTildeWildcardsAndComparatorSets() {
        assertTrue(CompatibilityAnalyzer.satisfiesVersion("1.5.0", "^1.2.0") == true)
        assertFalse(CompatibilityAnalyzer.satisfiesVersion("2.0.0", "^1.2.0") == true)
        assertTrue(CompatibilityAnalyzer.satisfiesVersion("1.2.9", "~1.2.0") == true)
        assertFalse(CompatibilityAnalyzer.satisfiesVersion("1.3.0", "~1.2.0") == true)
        assertTrue(CompatibilityAnalyzer.satisfiesVersion("1.2.8", "1.2.x") == true)
        assertFalse(CompatibilityAnalyzer.satisfiesVersion("1.3.0", "1.2.x") == true)
        assertTrue(CompatibilityAnalyzer.satisfiesVersion("1.5.0", ">=1.2.0 <2.0.0") == true)
        assertFalse(CompatibilityAnalyzer.satisfiesVersion("2.0.0", ">=1.2.0 <2.0.0") == true)
    }

    @Test
    fun supportsInclusiveAndExclusiveIntervals() {
        assertTrue(CompatibilityAnalyzer.satisfiesVersion("1.5.0", "[1.2.0,2.0.0)") == true)
        assertFalse(CompatibilityAnalyzer.satisfiesVersion("2.0.0", "[1.2.0,2.0.0)") == true)
        assertFalse(CompatibilityAnalyzer.satisfiesVersion("1.2.0", "(1.2.0,2.0.0]") == true)
        assertTrue(CompatibilityAnalyzer.satisfiesVersion("2.0.0", "(1.2.0,2.0.0]") == true)
    }

    @Test
    fun prereleaseDoesNotMasqueradeAsStableAndUnknownSyntaxStaysUnknown() {
        assertFalse(CompatibilityAnalyzer.satisfiesVersion("1.2.0-beta", "1.2.0") == true)
        assertTrue(CompatibilityAnalyzer.satisfiesVersion("1.2.0-beta", "1.2.0-beta") == true)
        assertFalse(CompatibilityAnalyzer.satisfiesVersion("1.2.0", "1.2.0-beta") == true)
        assertNull(CompatibilityAnalyzer.satisfiesVersion("1.2.0", "latest"))
        assertNull(CompatibilityAnalyzer.satisfiesVersion("unknown", ">=1.0.0"))
    }

    @Test
    fun rejectsVersionStringsContainingUnrelatedNumbers() {
        assertNull(CompatibilityAnalyzer.satisfiesVersion("release-2026-1", ">=2026.1"))
        assertNull(CompatibilityAnalyzer.satisfiesVersion("1.2.0", "not-a-version"))
    }

    @Test
    fun dependencyGraphShowsTransitiveLinksAndCircularReferences() {
        val files = listOf(file("app"), file("core"), file("base"))
        val analyses = listOf(
            metadata("app", dependencies = """[{"name":"core"}]"""),
            metadata("core", dependencies = """[{"name":"base"}]"""),
            metadata("base", dependencies = """[{"name":"app"}]""")
        )
        val graph = assess(files, analyses).dependencyGraph
        assertEquals(3, graph.edges.size)
        assertTrue(graph.nodes.any {
            it.fileId == "app" && it.isProfileRoot && it.status == DependencyGraphStatus.IN_PROFILE
        })
        assertTrue(graph.nodes.any {
            it.fileId == "core" && it.status == DependencyGraphStatus.AVAILABLE_LOCALLY
        })
        assertTrue(graph.nodes.any {
            it.fileId == "base" && it.status == DependencyGraphStatus.AVAILABLE_LOCALLY
        })
        assertTrue(graph.edges.any { it.isCycle })
    }

    @Test
    fun dependencyGraphDistinguishesMissingOptionalAndAmbiguousDependencies() {
        val files = listOf(file("app"), file("shared-a"), file("shared-b"))
        val analyses = listOf(
            metadata(
                "app",
                dependencies = """[
                    {"name":"missing-core"},
                    {"name":"optional-extra","optional":true},
                    {"name":"shared-core"}
                ]"""
            ),
            metadata("shared-a", modId = "shared-core"),
            metadata("shared-b", modId = "shared-core")
        )
        val graph = assess(files, analyses).dependencyGraph
        val targetById = graph.nodes.associateBy { it.id }
        val missingEdge = graph.edges.first { targetById[it.toNodeId]?.label == "missing-core" }
        val optionalEdge = graph.edges.first { targetById[it.toNodeId]?.label == "optional-extra" }
        val ambiguousEdge = graph.edges.first { targetById[it.toNodeId]?.status == DependencyGraphStatus.AMBIGUOUS }
        assertEquals(DependencyGraphStatus.MISSING, targetById[missingEdge.toNodeId]?.status)
        assertTrue(optionalEdge.optional)
        assertEquals(DependencyGraphStatus.MISSING, targetById[optionalEdge.toNodeId]?.status)
        assertEquals(DependencyGraphStatus.AMBIGUOUS, targetById[ambiguousEdge.toNodeId]?.status)
    }


    @Test
    fun explicitConflictDeclarationBlocksOnlyExactSelectedIdentity() {
        val files = listOf(file("app"), file("core"), file("core-extra"))
        val analyses = listOf(
            metadata("app", name = "MainMod", detectedComponents = "Declared conflict: CORE-ID"),
            metadata("core", modId = "core-id", name = "CoreLibrary"),
            metadata("core-extra", modId = "core-id-extra", name = "CoreLibrary Extra")
        )

        val report = assess(files, analyses, selected = setOf("app", "core", "core-extra"))

        assertTrue(report.issues.any {
            it.title == "MOD同士の競合宣言" && it.message.contains("MainMod") && it.message.contains("CoreLibrary")
        })
        assertFalse(report.issues.any {
            it.title == "MOD同士の競合宣言" && it.message.contains("CoreLibrary Extra")
        })
        assertEquals(CompatibilityState.INCOMPATIBLE, report.state)
    }

    @Test
    fun declaredConflictDoesNotBlockWhenTargetIsNotSelected() {
        val report = assess(
            listOf(file("app"), file("core")),
            listOf(
                metadata("app", detectedComponents = "Declared conflict: core"),
                metadata("core")
            ),
            selected = setOf("app")
        )

        assertFalse(report.issues.any { it.title == "MOD同士の競合宣言" })
    }

}
