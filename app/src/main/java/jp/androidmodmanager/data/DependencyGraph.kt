package jp.androidmodmanager.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.ArrayDeque
import java.util.Locale

enum class DependencyGraphStatus {
    IN_PROFILE, AVAILABLE_LOCALLY, MISSING, AMBIGUOUS, VERSION_MISMATCH, UNKNOWN
}

data class DependencyGraphNode(
    val id: String,
    val label: String,
    val version: String?,
    val status: DependencyGraphStatus,
    val fileId: String? = null,
    val isProfileRoot: Boolean = false
)

data class DependencyGraphEdge(
    val fromNodeId: String,
    val toNodeId: String,
    val versionConstraint: String,
    val optional: Boolean,
    val isCycle: Boolean = false
)

data class DependencyGraph(
    val nodes: List<DependencyGraphNode> = emptyList(),
    val edges: List<DependencyGraphEdge> = emptyList()
)

/** Bounded, read-only view of declared dependencies. */
object DependencyGraphBuilder {
    private data class Dependency(val name: String, val version: String, val optional: Boolean)
    private data class Candidate(val file: ImportedFile, val metadata: ModMetadata)
    private data class Pending(val metadata: ModMetadata, val path: Set<String>)

    fun build(
        files: List<ImportedFile>,
        analyses: List<ModMetadata>,
        selectedFileIds: Set<String>
    ): DependencyGraph {
        val filesById = files.associateBy { it.id }
        val metadataById = analyses.associateBy { it.fileId }
        val selectedFiles = files.filter { it.id in selectedFileIds }
        val selectedMetadata = selectedFiles
            .filter { it.fileType.uppercase(Locale.ROOT) in SUPPORTED_TYPES }
            .mapNotNull { metadataById[it.id] }
        val localCandidates = files
            .filter { it.fileType.uppercase(Locale.ROOT) in DEPENDENCY_TYPES }
            .mapNotNull { file -> metadataById[file.id]?.let { Candidate(file, it) } }
            .filterNot { isWindowsBinary(it.file, it.metadata) }

        val selectedByIdentity = selectedMetadata
            .flatMap { metadata -> metadata.identityAliases().map { identity -> identity to metadata } }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, matches) -> matches.distinctBy { it.fileId } }
        val localByIdentity = localCandidates
            .flatMap { candidate -> candidate.metadata.identityAliases().map { identity -> identity to candidate } }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, matches) -> matches.distinctBy { it.file.id } }

        val nodes = linkedMapOf<String, DependencyGraphNode>()
        val edges = mutableListOf<DependencyGraphEdge>()
        val queue = ArrayDeque<Pending>()
        val expanded = mutableSetOf<String>()

        selectedFiles.forEach { file ->
            val metadata = metadataById[file.id]
            nodes[fileNodeId(file.id)] = DependencyGraphNode(
                id = fileNodeId(file.id),
                label = metadata?.modName?.takeIf(String::isNotBlank) ?: file.displayName,
                version = metadata?.version,
                status = if (metadata == null) DependencyGraphStatus.UNKNOWN else DependencyGraphStatus.IN_PROFILE,
                fileId = file.id,
                isProfileRoot = true
            )
            if (metadata != null && file.fileType.uppercase(Locale.ROOT) in SUPPORTED_TYPES) {
                queue.addLast(Pending(metadata, setOf(metadata.fileId)))
            }
        }

        var dependencyIndex = 0
        while (queue.isNotEmpty() && nodes.size < MAX_GRAPH_NODES && edges.size < MAX_GRAPH_EDGES) {
            val pending = queue.removeFirst()
            val parent = pending.metadata
            if (!expanded.add(parent.fileId)) continue
            val dependencies = parseDependencies(parent.dependenciesJson) ?: continue

            dependencies.forEach { dependency ->
                if (nodes.size >= MAX_GRAPH_NODES || edges.size >= MAX_GRAPH_EDGES) return@forEach
                val dependencyIdentity = normalizeModIdentity(dependency.name)
                val selectedMatches = selectedByIdentity[dependencyIdentity].orEmpty()
                var targetMetadata: ModMetadata? = null
                val targetNode: DependencyGraphNode

                if (selectedMatches.size > 1) {
                    targetNode = unresolvedNode(parent.fileId, dependencyIndex++, dependency.name, DependencyGraphStatus.AMBIGUOUS)
                } else if (selectedMatches.size == 1) {
                    val match = selectedMatches.single()
                    targetMetadata = match
                    val check = CompatibilityAnalyzer.satisfiesVersion(match.version, dependency.version)
                    targetNode = fileNode(match, filesById[match.fileId], when (check) {
                        true -> DependencyGraphStatus.IN_PROFILE
                        false -> DependencyGraphStatus.VERSION_MISMATCH
                        null -> DependencyGraphStatus.UNKNOWN
                    })
                } else {
                    val matches = localByIdentity[dependencyIdentity].orEmpty()
                    val evaluated = matches.map { candidate ->
                        candidate to CompatibilityAnalyzer.satisfiesVersion(candidate.metadata.version, dependency.version)
                    }
                    val compatible = evaluated.filter { it.second == true }
                    if (compatible.size == 1) {
                        val match = compatible.single().first
                        targetMetadata = match.metadata
                        targetNode = fileNode(match.metadata, match.file, DependencyGraphStatus.AVAILABLE_LOCALLY)
                    } else if (compatible.size > 1 || matches.size > 1) {
                        targetNode = unresolvedNode(parent.fileId, dependencyIndex++, dependency.name, DependencyGraphStatus.AMBIGUOUS)
                    } else if (matches.size == 1) {
                        val match = matches.single()
                        targetNode = unresolvedNode(
                            parent.fileId,
                            dependencyIndex++,
                            dependency.name + " (" + (match.metadata.version ?: "版不明") + ")",
                            when (evaluated.single().second) {
                                false -> DependencyGraphStatus.VERSION_MISMATCH
                                null -> DependencyGraphStatus.UNKNOWN
                                true -> DependencyGraphStatus.AVAILABLE_LOCALLY
                            }
                        )
                    } else {
                        targetNode = unresolvedNode(parent.fileId, dependencyIndex++, dependency.name, DependencyGraphStatus.MISSING)
                    }
                }

                nodes.putIfAbsent(targetNode.id, targetNode)
                val cycle = targetMetadata?.fileId?.let { it in pending.path } ?: false
                edges += DependencyGraphEdge(
                    fromNodeId = fileNodeId(parent.fileId),
                    toNodeId = targetNode.id,
                    versionConstraint = dependency.version,
                    optional = dependency.optional,
                    isCycle = cycle
                )
                if (
                    targetMetadata != null && !cycle &&
                    targetNode.status in setOf(DependencyGraphStatus.IN_PROFILE, DependencyGraphStatus.AVAILABLE_LOCALLY) &&
                    targetMetadata.fileId !in expanded
                ) {
                    queue.addLast(Pending(targetMetadata, pending.path + targetMetadata.fileId))
                }
            }
        }
        return DependencyGraph(nodes.values.toList(), edges.toList())
    }

    private fun parseDependencies(raw: String): List<Dependency>? {
        if (raw.isBlank() || raw == "[]") return emptyList()
        return try {
            val array = JSONArray(raw)
            if (array.length() > MAX_DEPENDENCIES_PER_FILE) return null
            buildList {
                for (index in 0 until array.length()) {
                    val value = array.opt(index)
                    val dependency = when (value) {
                        is JSONObject -> Dependency(
                            firstString(value, "name", "id", "modId", "dependency"),
                            firstString(value, "version", "range", "versionRange"),
                            value.optBoolean("optional", false)
                        )
                        is String -> Dependency(value.trim(), "", false)
                        else -> null
                    }
                    if (dependency != null && dependency.name.isNotBlank()) add(dependency)
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun firstString(value: JSONObject, vararg keys: String): String {
        keys.forEach { key ->
            val candidate = value.optString(key).trim()
            if (candidate.isNotBlank() && candidate != "null") return candidate.take(150)
        }
        return ""
    }

    private fun fileNodeId(fileId: String): String = "file:" + fileId

    private fun fileNode(metadata: ModMetadata, file: ImportedFile?, status: DependencyGraphStatus) =
        DependencyGraphNode(
            id = fileNodeId(metadata.fileId),
            label = metadata.modName?.takeIf(String::isNotBlank) ?: file?.displayName ?: metadata.fileId,
            version = metadata.version,
            status = status,
            fileId = metadata.fileId
        )

    private fun unresolvedNode(parentFileId: String, index: Int, label: String, status: DependencyGraphStatus) =
        DependencyGraphNode(
            id = "dependency:" + parentFileId + ":" + index,
            label = label,
            version = null,
            status = status
        )

    private fun isWindowsBinary(file: ImportedFile, metadata: ModMetadata): Boolean {
        val isVerifiedAumod =
            file.fileType.equals("AUMOD", ignoreCase = true) &&
                metadata.detectedFormat.equals("AUMOD Android MOD package", ignoreCase = true) &&
                metadata.loader.equals("BepInEx Fusion", ignoreCase = true) &&
                metadata.detectedComponents.lineSequence().any {
                    it.trim().equals("AUMOD format: v1 verified", ignoreCase = true)
                }
        return !isVerifiedAumod && (
            file.fileType.equals("DLL", true) ||
                metadata.detectedFormat.contains("windows pe", ignoreCase = true) ||
                metadata.detectedComponents.contains(".dll", ignoreCase = true)
            )
    }

    private val SUPPORTED_TYPES = setOf("DLL", "ZIP", "AUMOD", "APK", "JSON", "XML", "ARCHIVE")
    private val DEPENDENCY_TYPES = setOf("ZIP", "AUMOD", "APK", "JSON", "XML", "ARCHIVE")
    private const val MAX_DEPENDENCIES_PER_FILE = 500
    private const val MAX_GRAPH_NODES = 500
    private const val MAX_GRAPH_EDGES = 1_000
}
