package jp.androidmodmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModIdentityAliasesTest {
    @Test
    fun dependencyCanResolveByDisplayNameWhenTargetHasSeparateStableId() {
        val parent = file("parent")
        val library = file("core")
        val parentMetadata = metadata(
            fileId = "parent",
            modName = "Main Mod",
            modId = "main-guid",
            dependencies = """[{"name":"Core Library","version":">=1.0.0"}]"""
        )
        val libraryMetadata = metadata(
            fileId = "core",
            modName = "Core Library",
            modId = "org.example.core"
        )

        val report = CompatibilityAnalyzer.assessProfile(
            files = listOf(parent, library),
            analyses = listOf(parentMetadata, libraryMetadata),
            selectedFileIds = setOf("parent", "core"),
            installedGameVersion = "2027.1"
        )

        assertEquals(0, report.unresolvedDependencyCount)
        assertTrue(report.issues.none { it.title == "必須依存MODが見つかりません" })
    }

    @Test
    fun dependencyGraphResolvesByDisplayNameWhenTargetHasSeparateStableId() {
        val parent = file("parent")
        val library = file("core")
        val parentMetadata = metadata(
            fileId = "parent",
            modName = "Main Mod",
            modId = "main-guid",
            dependencies = """[{"name":"Core Library","version":">=1.0.0"}]"""
        )
        val libraryMetadata = metadata(
            fileId = "core",
            modName = "Core Library",
            modId = "org.example.core"
        )

        val graph = DependencyGraphBuilder.build(
            files = listOf(parent, library),
            analyses = listOf(parentMetadata, libraryMetadata),
            selectedFileIds = setOf("parent", "core")
        )

        assertEquals(1, graph.edges.size)
        assertEquals("file:core", graph.edges.single().toNodeId)
        assertEquals(
            DependencyGraphStatus.IN_PROFILE,
            graph.nodes.single { it.id == "file:core" }.status
        )
    }

    private fun file(id: String) = ImportedFile(
        id = id,
        displayName = "$id.json",
        storedPath = "/not-used",
        mimeType = null,
        sizeBytes = 20,
        sha256 = id.padEnd(64, '0'),
        importedAt = 1,
        fileType = "JSON"
    )

    private fun metadata(
        fileId: String,
        modName: String,
        modId: String,
        dependencies: String = "[]"
    ) = ModMetadata(
        fileId = fileId,
        analyzedAt = 1,
        detectedFormat = "JSON metadata",
        modName = modName,
        version = "1.0.0",
        author = null,
        gameVersion = "2027.1",
        loader = "FusionCore",
        architecture = null,
        managedAssembly = null,
        manifestPath = "manifest.json",
        detectedComponents = "",
        warnings = "",
        modId = modId,
        dependenciesJson = dependencies
    )
}
