package jp.androidmodmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DependencyGraphBuilderTest {
    private fun file(id: String, type: String) = ImportedFile(
        id = id,
        displayName = "$id.$type",
        storedPath = "/not-used",
        mimeType = null,
        sizeBytes = 10L,
        sha256 = "a".repeat(64),
        importedAt = 1L,
        fileType = type
    )

    private fun metadata(
        fileId: String,
        name: String,
        dependencies: String = "[]",
        format: String
    ) = ModMetadata(
        fileId = fileId,
        analyzedAt = 1L,
        detectedFormat = format,
        modName = name,
        version = "1.0.0",
        author = null,
        gameVersion = "2026.1",
        loader = "BepInEx Fusion",
        architecture = null,
        managedAssembly = true,
        manifestPath = "aumod.json",
        detectedComponents = "AUMOD format: v1 verified",
        warnings = "",
        modId = fileId,
        dependenciesJson = dependencies
    )

    @Test
    fun verifiedAumodCanSatisfyAnotherPackagesDependency() {
        val main = file("main-mod", "ZIP")
        val aumod = file("shared-core", "AUMOD")
        val graph = DependencyGraphBuilder.build(
            files = listOf(main, aumod),
            analyses = listOf(
                metadata(
                    fileId = main.id,
                    name = "Main MOD",
                    dependencies = """[{"name":"shared-core","version":">=1.0.0"}]""",
                    format = "ZIP archive"
                ),
                metadata(
                    fileId = aumod.id,
                    name = "Shared Core",
                    format = "AUMOD Android MOD package"
                )
            ),
            selectedFileIds = setOf(main.id)
        )

        assertEquals(1, graph.edges.size)
        assertEquals("file:main-mod", graph.edges.single().fromNodeId)
        assertEquals("file:shared-core", graph.edges.single().toNodeId)
        assertTrue(graph.nodes.any {
            it.fileId == "shared-core" && it.status == DependencyGraphStatus.AVAILABLE_LOCALLY
        })
    }

    @Test
    fun selectedAumodCreatesDependencyGraphEdges() {
        val aumod = file("mobile-mod", "AUMOD")
        val core = file("shared-core", "ZIP")
        val graph = DependencyGraphBuilder.build(
            files = listOf(aumod, core),
            analyses = listOf(
                metadata(
                    fileId = aumod.id,
                    name = "Mobile MOD",
                    dependencies = """[{"name":"shared-core","version":">=1.0.0"}]""",
                    format = "AUMOD Android MOD package"
                ),
                metadata(
                    fileId = core.id,
                    name = "Shared Core",
                    format = "ZIP archive"
                )
            ),
            selectedFileIds = setOf(aumod.id)
        )

        assertEquals(1, graph.edges.size)
        assertEquals("file:mobile-mod", graph.edges.single().fromNodeId)
        assertEquals("file:shared-core", graph.edges.single().toNodeId)
        assertTrue(graph.nodes.any { it.fileId == "shared-core" && it.status == DependencyGraphStatus.AVAILABLE_LOCALLY })
    }
}
